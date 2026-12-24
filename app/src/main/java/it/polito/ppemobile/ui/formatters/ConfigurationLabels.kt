package it.polito.ppemobile.ui.formatters

import it.polito.ppemobile.models.enums.CVModel
import it.polito.ppemobile.models.enums.OffloadingStrategy
import it.polito.ppemobile.models.enums.Runtime

fun CVModel.displayName(): String = when (this) {
    CVModel.YOLO11N -> "YOLO11n · SH17"
    CVModel.YOLO11N_SH17_PICTOR -> "YOLO11n · SH17 + Pictor"
    CVModel.YOLO11N_V2 -> "YOLO11n · Dataset v2 · 640"
    CVModel.YOLO11S -> "YOLO11s"
    CVModel.YOLO26N -> "YOLO26n · SH17 + Pictor"
    CVModel.YOLO26N_V2 -> "YOLO26n · Dataset v2 · 640"
    CVModel.YOLO26N_V2_960 -> "YOLO26n · Dataset v2 · 960"
    CVModel.YOLO11N_V2_640_W8A8_PER_TENSOR -> "YOLO11n · Dataset v2 · 640 · W8A8"
    CVModel.YOLO26N_V2_640_W8A8_PER_TENSOR -> "YOLO26n · Dataset v2 · 640 · W8A8"
    CVModel.YOLO26N_V2_960_W8A8_PER_TENSOR -> "YOLO26n · Dataset v2 · 960 · W8A8"
    CVModel.YOLO26N_V2_640_W8A32_DYNAMIC -> "YOLO26n · 640 · W8A32 per-channel"
    CVModel.YOLO11N_V2_640_W8A32_PER_CHANNEL -> "YOLO11n · 640 · W8A32 per-channel"
    CVModel.YOLO26N_V2_960_W8A32_PER_CHANNEL -> "YOLO26n · 960 · W8A32 per-channel"
    CVModel.YOLO26N_V2_640_W8A32_PER_TENSOR -> "YOLO26n · 640 · W8A32 per-tensor"
    CVModel.YOLO11N_V2_640_W8A32_PER_TENSOR -> "YOLO11n · 640 · W8A32 per-tensor"
    CVModel.YOLO26N_V2_960_W8A32_PER_TENSOR -> "YOLO26n · 960 · W8A32 per-tensor"
    CVModel.YOLO26N_V2_640_W8A8_STATIC -> "YOLO26n · 640 · W8A8 PTQ (test)"
}

fun CVModel.supportingText(): String = when (this) {
    CVModel.YOLO11N -> "FP32 · SH17 baseline · best checkpoint (100 epochs)"
    CVModel.YOLO11N_SH17_PICTOR ->
        "FP32 · SH17 + Pictor-PPE · best checkpoint (100 epochs)"
    CVModel.YOLO11N_V2 ->
        "FP32 · 640 × 640 · SH17 + Pictor-PPE + Construction-PPE · best checkpoint"
    CVModel.YOLO11S -> "Model artifact not available"
    CVModel.YOLO26N ->
        "FP32 · SH17 + Pictor-PPE · best checkpoint (100 epochs)"
    CVModel.YOLO26N_V2 ->
        "FP32 · 640 × 640 · SH17 + Pictor-PPE + Construction-PPE · best checkpoint"
    CVModel.YOLO26N_V2_960 ->
        "FP32 · 960 × 960 · same frozen PPE Dataset v2 · best checkpoint"
    CVModel.YOLO11N_V2_640_W8A8_PER_TENSOR,
    CVModel.YOLO26N_V2_640_W8A8_PER_TENSOR,
    CVModel.YOLO26N_V2_960_W8A8_PER_TENSOR ->
        "W8A8 static per-tensor PTQ · frozen PPE Dataset v2; NPU placement verified with diagnostic LiteRT 2.2.0"
    CVModel.YOLO26N_V2_640_W8A32_DYNAMIC,
    CVModel.YOLO11N_V2_640_W8A32_PER_CHANNEL,
    CVModel.YOLO26N_V2_960_W8A32_PER_CHANNEL ->
        "W8A32 dynamic per-channel PTQ · CPU artifact · frozen PPE Dataset v2"
    CVModel.YOLO26N_V2_640_W8A32_PER_TENSOR,
    CVModel.YOLO11N_V2_640_W8A32_PER_TENSOR,
    CVModel.YOLO26N_V2_960_W8A32_PER_TENSOR ->
        "W8A32 dynamic per-tensor PTQ · GPU/NPU artifact · CPU fallback prohibited"
    CVModel.YOLO26N_V2_640_W8A8_STATIC ->
        "Experimental W8A8 static PTQ · 640 × 640 · calibration on 320 validation images; accuracy degradation observed"
}

fun Runtime.displayName(): String = when (this) {
    Runtime.TFLITE -> "TensorFlow Lite"
    Runtime.ONNX_RUNTIME -> "ONNX Runtime"
    Runtime.REMOTE_SERVER -> "Remote Server"
}

fun OffloadingStrategy.displayName(): String = when (this) {
    OffloadingStrategy.ALWAYS_LOCAL -> "Always Local"
    OffloadingStrategy.ALWAYS_OFFLOAD -> "Always Offload"
    OffloadingStrategy.GREEDY -> "Greedy"
    OffloadingStrategy.REINFORCEMENT_LEARNING -> "Reinforcement Learning"
}
