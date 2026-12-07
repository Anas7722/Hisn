# Offline On-Device Vision Models (`:vision-shield`)

All models are bundled locally inside the APK (`Zero-Cloud`, `Offline-Ready`, total `5,769,938` bytes / `5.5 MB`, strictly `< 25 MB`).

| Asset | Purpose | Quantization / Precision | Upstream Source | License | Size (bytes) | SHA-256 |
|---|---|---|---|---|---:|---|
| `blaze_face_short_range.tflite` | Stage 1A: Fast face detection (`128x128`) | Float16-quantized weights (`TFL3`) | MediaPipe BlazeFace (`https://storage.googleapis.com/mediapipe-models/face_detector/blaze_face_short_range/float16/1/blaze_face_short_range.tflite`) | Apache-2.0 | 229746 | `b4578f35940bf5a1a655214a1cce5cab13eba73c1297cd78e1a04c2380b0152f` |
| `ssd_mobilenet_v1_person_quant.tflite` | Stage 1B: Person bounding-box detection (`300x300`, COCO class `0 = person`) | Full UINT8/INT8 quantized (`TFL3`) | TensorFlow Hosted Models (`https://storage.googleapis.com/download.tensorflow.org/models/tflite/coco_ssd_mobilenet_v1_1.0_quant_2018_06_29.zip`) | Apache-2.0 | 4183312 | `e4b118e5e4531945de2e659742c7c590f7536f8d0ed26d135abcfe83b4779d13` |
| `gender_classifier_q.tflite` | Stage 2: Face gender classification (`128x128`, `[male, female]`) | Quantized weights (`TFL3`) | `shubham0204/Age-Gender_Estimation_TF-Android` (`model_gender_q.tflite`) | MIT | 1356880 | `7ab000d530a005ccd605a2826485b23d08690d0e4fb23bc4589a5b03861750c0` |
