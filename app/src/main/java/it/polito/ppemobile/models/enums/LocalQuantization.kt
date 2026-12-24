package it.polito.ppemobile.models.enums

/** FP16_GPU reuses FP32 weights but requests explicit FP16 GPU compute precision. */
enum class LocalQuantization {
    FP32,
    FP16_GPU,
    W8A32_DYNAMIC,
    W8A8_STATIC
}
