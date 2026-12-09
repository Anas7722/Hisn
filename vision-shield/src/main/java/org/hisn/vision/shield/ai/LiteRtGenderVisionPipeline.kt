package org.hisn.vision.shield.ai

import android.content.Context
import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import org.hisn.vision.shield.GenderTarget
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * Offline on-device LiteRT inference pipeline (ADR-003, ADR-004, Phase 3):
 * 1. Stage 1A: BlazeFace short-range (`128x128`, float32 `[-1, 1]`) detects faces in `< 15ms`.
 * 2. Stage 2: Quantized Gender Classifier (`128x128`, float32 `[0, 1]`) classifies each detected face.
 * 3. Stage 1B: Quantized SSD MobileNet V1 (`300x300`, uint8) detects full person boxes when needed
 *    to expand targeted face masks over the person's full silhouette (and for occluded persons in `BOTH`).
 *
 * Strictly `Memory-Only` (`Zero-Disk-Write`) and `No Wall-Clock` (`System.nanoTime()`).
 */
class LiteRtGenderVisionPipeline private constructor(
    private val faceInterpreter: Interpreter,
    private val personInterpreter: Interpreter,
    private val genderInterpreter: Interpreter,
) : GenderVisionAnalyzer {

    private val faceInputBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(4 * FACE_INPUT_SIZE * FACE_INPUT_SIZE * 3).order(ByteOrder.nativeOrder())
    private val facePixels = IntArray(FACE_INPUT_SIZE * FACE_INPUT_SIZE)
    private val faceLetterboxBitmap = Bitmap.createBitmap(FACE_INPUT_SIZE, FACE_INPUT_SIZE, Bitmap.Config.ARGB_8888)
    private val faceLetterboxCanvas = Canvas(faceLetterboxBitmap)

    private val genderInputBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(4 * GENDER_INPUT_SIZE * GENDER_INPUT_SIZE * 3).order(ByteOrder.nativeOrder())
    private val genderPixels = IntArray(GENDER_INPUT_SIZE * GENDER_INPUT_SIZE)
    private val genderLetterboxBitmap = Bitmap.createBitmap(GENDER_INPUT_SIZE, GENDER_INPUT_SIZE, Bitmap.Config.ARGB_8888)
    private val genderLetterboxCanvas = Canvas(genderLetterboxBitmap)

    private val personInputBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(PERSON_INPUT_SIZE * PERSON_INPUT_SIZE * 3).order(ByteOrder.nativeOrder())
    private val personPixels = IntArray(PERSON_INPUT_SIZE * PERSON_INPUT_SIZE)

    private val faceRegressors = Array(1) { Array(BlazeFaceDecoder.NUM_BOXES) { FloatArray(16) } }
    private val faceScores = Array(1) { Array(BlazeFaceDecoder.NUM_BOXES) { FloatArray(1) } }
    private val faceOutputs: MutableMap<Int, Any> = resolveBlazeFaceOutputMap()

    private val personBoxes = Array(1) { Array(SSD_MAX_DETECTIONS) { FloatArray(4) } }
    private val personClasses = Array(1) { FloatArray(SSD_MAX_DETECTIONS) }
    private val personScores = Array(1) { FloatArray(SSD_MAX_DETECTIONS) }
    private val personCount = FloatArray(1)
    private val personOutputs: Map<Int, Any> = mapOf(
        0 to personBoxes,
        1 to personClasses,
        2 to personScores,
        3 to personCount,
    )

    private val genderOutput = Array(1) { FloatArray(2) }

    @Synchronized
    override fun analyzeFrame(
        frame: Bitmap,
        target: GenderTarget,
        blurStyle: VisionBlurStyle,
        minConfidence: Float,
    ): FrameAnalysisResult {
        val startNs = System.nanoTime()
        if (frame.width <= 0 || frame.height <= 0) {
            return FrameAnalysisResult(emptyList(), false, 0, 0, 0L)
        }

        val faces = detectFaces(frame)
        val classifiedFaces = ArrayList<PersonFaceAssociator.ClassifiedFace>(faces.size)

        for (face in faces) {
            val prediction = classifyFaceGender(frame, face.box, minConfidence)
            classifiedFaces += PersonFaceAssociator.ClassifiedFace(face = face, gender = prediction)
        }

        val hasMatchingFace = classifiedFaces.any { PersonFaceAssociator.matchesTarget(it.gender.label, target) }
        val persons = if (hasMatchingFace || target == GenderTarget.BOTH) {
            detectPersons(frame)
        } else {
            emptyList()
        }

        val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
        return PersonFaceAssociator.resolveBlurRegions(
            facesWithGender = classifiedFaces,
            persons = persons,
            target = target,
            blurStyle = blurStyle,
            inferenceLatencyMs = elapsedMs,
        )
    }

    private fun resolveBlazeFaceOutputMap(): MutableMap<Int, Any> {
        val map = HashMap<Int, Any>(2)
        for (i in 0 until faceInterpreter.outputTensorCount) {
            val shape = faceInterpreter.getOutputTensor(i).shape()
            if (shape.lastOrNull() == 16) {
                map[i] = faceRegressors
            } else {
                map[i] = faceScores
            }
        }
        if (map.size < 2) {
            map[0] = faceRegressors
            map[1] = faceScores
        }
        return map
    }

    private fun detectFaces(frame: Bitmap): List<DetectedFace> {
        val fw = frame.width.coerceAtLeast(1)
        val fh = frame.height.coerceAtLeast(1)
        val scale = minOf(FACE_INPUT_SIZE.toFloat() / fw, FACE_INPUT_SIZE.toFloat() / fh)
        val scaledW = (fw * scale).toInt().coerceIn(1, FACE_INPUT_SIZE)
        val scaledH = (fh * scale).toInt().coerceIn(1, FACE_INPUT_SIZE)
        val padX = (FACE_INPUT_SIZE - scaledW) / 2
        val padY = (FACE_INPUT_SIZE - scaledH) / 2

        faceLetterboxCanvas.drawColor(Color.BLACK)
        faceLetterboxCanvas.drawBitmap(
            frame,
            Rect(0, 0, fw, fh),
            Rect(padX, padY, padX + scaledW, padY + scaledH),
            null,
        )

        faceLetterboxBitmap.getPixels(facePixels, 0, FACE_INPUT_SIZE, 0, 0, FACE_INPUT_SIZE, FACE_INPUT_SIZE)
        faceInputBuffer.rewind()
        for (pixel in facePixels) {
            val r = (pixel shr 16) and 0xFF
            val g = (pixel shr 8) and 0xFF
            val b = pixel and 0xFF
            faceInputBuffer.putFloat((r - 127.5f) / 127.5f)
            faceInputBuffer.putFloat((g - 127.5f) / 127.5f)
            faceInputBuffer.putFloat((b - 127.5f) / 127.5f)
        }
        faceInputBuffer.rewind()
        faceInterpreter.runForMultipleInputsOutputs(arrayOf<Any>(faceInputBuffer), faceOutputs)

        val rawFaces = BlazeFaceDecoder.decode(
            regressors = faceRegressors[0],
            scores = faceScores[0],
            scoreThreshold = 0.48f,
        )
        return rawFaces.mapNotNull { face ->
            val unboxed = NormalizedRect(
                left = (face.box.left * FACE_INPUT_SIZE - padX) / scaledW.toFloat(),
                top = (face.box.top * FACE_INPUT_SIZE - padY) / scaledH.toFloat(),
                right = (face.box.right * FACE_INPUT_SIZE - padX) / scaledW.toFloat(),
                bottom = (face.box.bottom * FACE_INPUT_SIZE - padY) / scaledH.toFloat(),
            ).clamped()
            if (unboxed.area > 0.0004f) face.copy(box = unboxed) else null
        }
    }

    private fun classifyFaceGender(
        frame: Bitmap,
        box: NormalizedRect,
        minConfidence: Float,
    ): GenderPrediction {
        val padW = box.width * 0.10f
        val padH = box.height * 0.10f
        val left = ((box.left - padW) * frame.width).toInt().coerceIn(0, (frame.width - 1).coerceAtLeast(0))
        val top = ((box.top - padH) * frame.height).toInt().coerceIn(0, (frame.height - 1).coerceAtLeast(0))
        val right = ((box.right + padW) * frame.width).toInt().coerceIn(left + 1, frame.width)
        val bottom = ((box.bottom + padH) * frame.height).toInt().coerceIn(top + 1, frame.height)
        val cropW = (right - left).coerceAtLeast(1)
        val cropH = (bottom - top).coerceAtLeast(1)

        // Preserve 1:1 face aspect ratio inside 128x128 gender input
        val scale = minOf(GENDER_INPUT_SIZE.toFloat() / cropW, GENDER_INPUT_SIZE.toFloat() / cropH)
        val dstW = (cropW * scale).toInt().coerceIn(1, GENDER_INPUT_SIZE)
        val dstH = (cropH * scale).toInt().coerceIn(1, GENDER_INPUT_SIZE)
        val dx = (GENDER_INPUT_SIZE - dstW) / 2
        val dy = (GENDER_INPUT_SIZE - dstH) / 2

        genderLetterboxCanvas.drawColor(Color.BLACK)
        genderLetterboxCanvas.drawBitmap(
            frame,
            Rect(left, top, right, bottom),
            Rect(dx, dy, dx + dstW, dy + dstH),
            null,
        )
        genderLetterboxBitmap.getPixels(
            genderPixels,
            0,
            GENDER_INPUT_SIZE,
            0,
            0,
            GENDER_INPUT_SIZE,
            GENDER_INPUT_SIZE,
        )
        genderInputBuffer.rewind()
        for (pixel in genderPixels) {
            genderInputBuffer.putFloat(((pixel shr 16) and 0xFF) / 255.0f)
            genderInputBuffer.putFloat(((pixel shr 8) and 0xFF) / 255.0f)
            genderInputBuffer.putFloat((pixel and 0xFF) / 255.0f)
        }
        genderInputBuffer.rewind()
        genderOutput[0][0] = 0f
        genderOutput[0][1] = 0f
        genderInterpreter.run(genderInputBuffer, genderOutput)
        return PersonFaceAssociator.classifyGender(
            maleProb = genderOutput[0][0],
            femaleProb = genderOutput[0][1],
            minConfidence = minConfidence,
        )
    }

    private fun detectPersons(frame: Bitmap): List<DetectedPerson> {
        val resized = if (frame.width == PERSON_INPUT_SIZE && frame.height == PERSON_INPUT_SIZE) {
            frame
        } else {
            Bitmap.createScaledBitmap(frame, PERSON_INPUT_SIZE, PERSON_INPUT_SIZE, true)
        }
        try {
            resized.getPixels(personPixels, 0, PERSON_INPUT_SIZE, 0, 0, PERSON_INPUT_SIZE, PERSON_INPUT_SIZE)
            personInputBuffer.rewind()
            for (pixel in personPixels) {
                personInputBuffer.put(((pixel shr 16) and 0xFF).toByte())
                personInputBuffer.put(((pixel shr 8) and 0xFF).toByte())
                personInputBuffer.put((pixel and 0xFF).toByte())
            }
            personInputBuffer.rewind()
            personInterpreter.runForMultipleInputsOutputs(arrayOf<Any>(personInputBuffer), personOutputs)

            val count = personCount[0].toInt().coerceIn(0, SSD_MAX_DETECTIONS)
            val detected = ArrayList<DetectedPerson>(count)
            for (i in 0 until count) {
                val classIdx = personClasses[0][i].toInt()
                val score = personScores[0][i]
                if (classIdx != COCO_PERSON_CLASS_ID || score < 0.48f) continue
                val coords = personBoxes[0][i]
                val rect = NormalizedRect(
                    left = coords[1],
                    top = coords[0],
                    right = coords[3],
                    bottom = coords[2],
                ).clamped()
                if (rect.area > 0.002f) {
                    detected += DetectedPerson(box = rect, score = score)
                }
            }
            return detected
        } finally {
            if (resized !== frame) {
                resized.recycle()
            }
        }
    }

    @Synchronized
    override fun close() {
        runCatching { faceInterpreter.close() }
        runCatching { personInterpreter.close() }
        runCatching { genderInterpreter.close() }
        runCatching { faceLetterboxBitmap.recycle() }
        runCatching { genderLetterboxBitmap.recycle() }
    }

    companion object {
        const val ASSET_FACE_MODEL = "models/blaze_face_short_range.tflite"
        const val ASSET_PERSON_MODEL = "models/ssd_mobilenet_v1_person_quant.tflite"
        const val ASSET_GENDER_MODEL = "models/gender_classifier_q.tflite"

        private const val FACE_INPUT_SIZE = 128
        private const val GENDER_INPUT_SIZE = 128
        private const val PERSON_INPUT_SIZE = 300
        private const val SSD_MAX_DETECTIONS = 10
        private const val COCO_PERSON_CLASS_ID = 0

        fun create(context: Context): LiteRtGenderVisionPipeline {
            val assets = context.applicationContext.assets
            val options = Interpreter.Options().apply {
                setNumThreads(2)
                setUseXNNPACK(true)
            }
            val face = Interpreter(loadMappedAsset(assets, ASSET_FACE_MODEL), options)
            val person = Interpreter(loadMappedAsset(assets, ASSET_PERSON_MODEL), options)
            val gender = Interpreter(loadMappedAsset(assets, ASSET_GENDER_MODEL), options)
            return LiteRtGenderVisionPipeline(
                faceInterpreter = face,
                personInterpreter = person,
                genderInterpreter = gender,
            )
        }

        private fun loadMappedAsset(assets: AssetManager, assetPath: String): MappedByteBuffer {
            return assets.openFd(assetPath).use { afd ->
                FileInputStream(afd.fileDescriptor).use { fis ->
                    fis.channel.map(FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength)
                }
            }
        }
    }
}
