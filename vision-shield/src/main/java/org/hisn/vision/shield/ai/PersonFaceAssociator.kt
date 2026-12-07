package org.hisn.vision.shield.ai

import org.hisn.vision.shield.GenderTarget

/**
 * Pairs detected faces + gender predictions with detected person bounding boxes,
 * producing final targeted or full-screen blur regions aligned with [GenderTarget].
 */
object PersonFaceAssociator {

    data class ClassifiedFace(
        val face: DetectedFace,
        val gender: GenderPrediction,
    )

    fun classifyGender(
        maleProb: Float,
        femaleProb: Float,
        minConfidence: Float = GenderVisionAnalyzer.DEFAULT_MIN_CONFIDENCE,
    ): GenderPrediction {
        val safeMale = maleProb.coerceIn(0f, 1f)
        val safeFemale = femaleProb.coerceIn(0f, 1f)
        val total = safeMale + safeFemale
        val normMale = if (total > 0f) safeMale / total else 0.5f
        val normFemale = if (total > 0f) safeFemale / total else 0.5f

        val (label, confidence) = when {
            normFemale >= normMale && normFemale >= minConfidence ->
                DetectedGender.FEMALE to normFemale
            normMale > normFemale && normMale >= minConfidence ->
                DetectedGender.MALE to normMale
            else -> DetectedGender.UNKNOWN to maxOf(normMale, normFemale)
        }

        return GenderPrediction(
            maleProbability = normMale,
            femaleProbability = normFemale,
            label = label,
            confidence = confidence,
        )
    }

    fun matchesTarget(gender: DetectedGender, target: GenderTarget): Boolean = when (target) {
        GenderTarget.FEMALE -> gender == DetectedGender.FEMALE
        GenderTarget.MALE -> gender == DetectedGender.MALE
        GenderTarget.BOTH -> true
    }

    fun expandFaceToUpperBody(faceBox: NormalizedRect): NormalizedRect {
        val w = faceBox.width
        val h = faceBox.height
        return NormalizedRect(
            left = faceBox.left - w * 0.65f,
            top = faceBox.top - h * 0.35f,
            right = faceBox.right + w * 0.65f,
            bottom = faceBox.bottom + h * 2.20f,
        ).clamped()
    }

    fun resolveBlurRegions(
        facesWithGender: List<ClassifiedFace>,
        persons: List<DetectedPerson>,
        target: GenderTarget,
        blurStyle: VisionBlurStyle,
        inferenceLatencyMs: Long = 0L,
        personScoreThreshold: Float = 0.52f,
    ): FrameAnalysisResult {
        val matchingRegions = ArrayList<BlurRegion>()

        for (item in facesWithGender) {
            if (!matchesTarget(item.gender.label, target)) continue

            val paddedFace = expandFaceToUpperBody(item.face.box)
            val enclosingPerson = persons
                .filter { it.score >= personScoreThreshold && it.box.containsCenterOf(item.face.box) }
                .minByOrNull { it.box.area }

            val finalBox = if (enclosingPerson != null) {
                enclosingPerson.box.union(paddedFace)
            } else {
                paddedFace
            }

            matchingRegions += BlurRegion(
                box = finalBox,
                gender = item.gender.label,
                confidence = item.gender.confidence,
            )
        }

        // In BOTH mode, also mask high-confidence person silhouettes whose face is turned away / occluded.
        if (target == GenderTarget.BOTH) {
            for (person in persons) {
                if (person.score < personScoreThreshold) continue
                val alreadyCovered = matchingRegions.any { region ->
                    region.box.iou(person.box) > 0.25f || person.box.containsCenterOf(region.box)
                }
                if (!alreadyCovered) {
                    matchingRegions += BlurRegion(
                        box = person.box.clamped(),
                        gender = DetectedGender.UNKNOWN,
                        confidence = person.score,
                    )
                }
            }
        }

        val deduplicated = deduplicateRegions(matchingRegions)
        val shouldFullScreen = blurStyle == VisionBlurStyle.FULL_SCREEN && deduplicated.isNotEmpty()
        val finalRegions = if (shouldFullScreen) {
            val top = deduplicated.maxByOrNull { it.confidence }
            listOf(
                BlurRegion(
                    box = NormalizedRect(0f, 0f, 1f, 1f),
                    gender = top?.gender ?: DetectedGender.UNKNOWN,
                    confidence = top?.confidence ?: 1f,
                ),
            )
        } else {
            deduplicated
        }

        return FrameAnalysisResult(
            blurRegions = finalRegions,
            shouldBlurFullScreen = shouldFullScreen,
            detectedFaceCount = facesWithGender.size,
            detectedPersonCount = persons.count { it.score >= personScoreThreshold },
            inferenceLatencyMs = inferenceLatencyMs,
        )
    }

    private fun deduplicateRegions(regions: List<BlurRegion>): List<BlurRegion> {
        if (regions.size <= 1) return regions
        val sorted = regions.sortedByDescending { it.confidence }
        val kept = ArrayList<BlurRegion>(sorted.size)
        for (region in sorted) {
            val duplicate = kept.any { existing -> existing.box.iou(region.box) > 0.65f }
            if (!duplicate) {
                kept += region
            }
        }
        return kept
    }
}
