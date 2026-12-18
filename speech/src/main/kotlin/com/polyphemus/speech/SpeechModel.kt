package com.polyphemus.speech

class SpeechFile(val name: String, val size: Long, val sha256: String)

/** The offline recognizers offered in Models → Speech, each pinned to one Hugging Face commit. */
enum class SpeechModel(
    val title: String,
    val repo: String,
    val revision: String,
    /** Null: English only. */
    val languages: Int?,
    val license: String,
    val files: List<SpeechFile>,
) {
    PARAKEET(
        "Parakeet TDT 0.6B v3",
        "csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8",
        "47ae16ffe8296c615b38407145d645adf5f9e8c0",
        languages = 25,
        license = "CC BY 4.0",
        files = listOf(
            SpeechFile("encoder.int8.onnx", 653_312_901, "269c3819b33395c9a85b68afa6378d76cb52ccb2f38cb9e657285c23e0a1ebe8"),
            SpeechFile("decoder.int8.onnx", 11_845_274, "0222a86147299d4dee90edf95b6d13827edb42ad8b7c9cf0b2582f030937c0b5"),
            SpeechFile("joiner.int8.onnx", 6_355_277, "cbd02f3696e9944970111fb439d9c3fd365a80374565f13f2b9c7007d253fc98"),
            SpeechFile("tokens.txt", 93_939, "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d"),
        ),
    ),
    MOONSHINE(
        "Moonshine v2 Base",
        "csukuangfj2/sherpa-onnx-moonshine-base-en-quantized-2026-02-27",
        "8f4d6c58c03d40bcea40043bb7120a878f2bbef6",
        languages = null,
        license = "MIT",
        files = listOf(
            SpeechFile("encoder_model.ort", 31_326_816, "7c66495948d0d08ec1af454cd4b5514862ae6511e94712a60e6d83eaec8dc8cf"),
            SpeechFile("decoder_model_merged.ort", 109_424_400, "d9d7b333af34bc552580576ddcf248a1c6c839e0d3b43b09afb9376ed009899d"),
            SpeechFile("tokens.txt", 549_350, "2870d843e14c1e187bf1913a521562a63b53933814bd7f2145120468f494a049"),
        ),
    ),
    ;

    val bytes: Long get() = files.sumOf { it.size }

    companion object {
        const val RATE = 16_000
    }
}
