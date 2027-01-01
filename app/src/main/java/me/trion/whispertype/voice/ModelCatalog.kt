package me.trion.whispertype.voice


data class LanguageOption(
    val code: String,
    val title: String,
)

object ModelCatalog {
    const val DEFAULT_ID = "base.en"
    const val IMPORT_ID = "import"
    const val LEGACY_FOLDER = "whisper_small_int8"
    const val AUTO_LANGUAGE = ""
    const val ENGLISH_LANGUAGE = "en"

    val entries: List<ModelSpec> by lazy {
        listOf(
        nemotronStreaming(),
        tinyAsrEn(),
        whisper("tiny.en", "Whisper Tiny EN", 104, multilingual = false),
        whisper("base.en", "Whisper Base EN", 161, multilingual = false),
        whisper("small.en", "Whisper Small EN", 375, multilingual = false),
        whisper("small", "Whisper Small Multilingual", 375, multilingual = true),
        ModelSpec(
            id = "oriserve-swift",
            title = "Oriserve Swift Hindi2Hinglish",
            approxSizeMb = 161,
            layout = ModelLayout.Whisper(
                encoder = "hi-hinglish-swift/encoder.int8.onnx",
                decoder = "hi-hinglish-swift/decoder.int8.onnx",
                tokens = "hi-hinglish-swift/tokens.txt",
            ),
            languagePolicy = LanguagePolicy.Fixed("hi", "Hindi / Hinglish (Romanized)"),
            artifacts = listOf(
                ModelArtifact("hi-hinglish-swift/encoder.int8.onnx", "https://huggingface.co/parismitaglobalsolutions/indicconformer-sherpa-onnx/resolve/9721eb71eea141fae0982cfcdb9dd2e3d4953c4a/hi-hinglish-swift/encoder.int8.onnx", 29122029L, "817f10919051ba8c784935a54da22683fceefd45a8c3547e68369204fc36c5ff"),
                ModelArtifact("hi-hinglish-swift/decoder.int8.onnx", "https://huggingface.co/parismitaglobalsolutions/indicconformer-sherpa-onnx/resolve/9721eb71eea141fae0982cfcdb9dd2e3d4953c4a/hi-hinglish-swift/decoder.int8.onnx", 130781044L, "19e88530a38a00af1744bc2c9340e72d4687f017e19b37b1b6c69c2b5128fc12"),
                ModelArtifact("hi-hinglish-swift/tokens.txt", "https://huggingface.co/parismitaglobalsolutions/indicconformer-sherpa-onnx/resolve/9721eb71eea141fae0982cfcdb9dd2e3d4953c4a/hi-hinglish-swift/tokens.txt", 816730L, "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126"),
            ),
            description = "Hindi and Hinglish transcription in Romanized script; no Devanagari transliteration.",
            sourceUrl = "https://huggingface.co/Oriserve/Whisper-Hindi2Hinglish-Swift",
            license = "Apache-2.0",
            revision = "9721eb71eea141fae0982cfcdb9dd2e3d4953c4a",
        ),
        ModelSpec(
            id = "indicconformer-hi",
            title = "IndicConformer Hindi",
            approxSizeMb = 198,
            layout = ModelLayout.NemoCtc(
                model = "model.int8.onnx",
                tokens = "tokens.txt",
            ),
            // AI4Bharat IndicConformer is Hindi only; no language picker needed.
            languagePolicy = LanguagePolicy.Fixed("hi", "Hindi (Devanagari)"),
            artifacts = listOf(
                ModelArtifact(
                    "model.int8.onnx",
                    "https://huggingface.co/parismitaglobalsolutions/indicconformer-sherpa-onnx/resolve/9721eb71eea141fae0982cfcdb9dd2e3d4953c4a/hi/model.int8.onnx",
                    197595593L,
                    "915c71e04dd7e5378a4057fdebb252b3a587188e4e99db6d7ce0909ad5ad05fa",
                ),
                ModelArtifact(
                    "tokens.txt",
                    "https://huggingface.co/parismitaglobalsolutions/indicconformer-sherpa-onnx/resolve/9721eb71eea141fae0982cfcdb9dd2e3d4953c4a/tokens.txt",
                    67605L,
                    "ee60967630213f31951817ac8b402b92ec18cce80718a24a49b388e56672dfb2",
                ),
            ),
            description = "Hindi in Devanagari script, measured 3% character error on real FLEURS speech; plain words without punctuation or capitals.",
            sourceUrl = "https://huggingface.co/ai4bharat/indicconformer_stt_hi_hybrid_ctc_rnnt_large",
            license = "MIT",
            revision = "9721eb71eea141fae0982cfcdb9dd2e3d4953c4a",
        ),
        ModelSpec(
            id = "parakeet-ctc-110m",
            title = "Parakeet TDT CTC 110M English",
            approxSizeMb = 132,
            layout = ModelLayout.NemoCtc(
                model = "model.int8.onnx",
                tokens = "tokens.txt",
            ),
            languagePolicy = LanguagePolicy.Fixed("en", "English"),
            artifacts = listOf(
                ModelArtifact("model.int8.onnx", "https://huggingface.co/VocaHQ/sherpa-onnx-nemo-parakeet-tdt-ctc-110m-en-int8/resolve/43869f73831659dd8b0ccee617ee42474b7aa974/model.int8.onnx", 131652171L, "9177a9146cf32ee0cc8152276ef95116f312018d316be37ccf57f7efea81fc1a"),
                ModelArtifact("tokens.txt", "https://huggingface.co/VocaHQ/sherpa-onnx-nemo-parakeet-tdt-ctc-110m-en-int8/resolve/43869f73831659dd8b0ccee617ee42474b7aa974/tokens.txt", 9953L, "450e56bd2f036fe5b6aa821865838cc5aa9d8b0106134ce9a9ba0664abe6cd10"),
            ),
            description = "English NeMo CTC model with casing and punctuation.",
            sourceUrl = "https://huggingface.co/VocaHQ/sherpa-onnx-nemo-parakeet-tdt-ctc-110m-en-int8",
            license = "CC-BY-4.0",
            revision = "43869f73831659dd8b0ccee617ee42474b7aa974",
        ),
        ModelSpec(
            id = "canary-180m-flash",
            title = "Canary 180M Flash EN/ES/DE/FR",
            approxSizeMb = 207,
            layout = ModelLayout.Canary(
                encoder = "encoder.int8.onnx",
                decoder = "decoder.int8.onnx",
                tokens = "tokens.txt",
            ),
            // The forced output language must stay inside the trained set; never auto.
            languagePolicy = LanguagePolicy.Selectable(listOf("en", "es", "de", "fr"), defaultCode = "en"),
            artifacts = listOf(
                ModelArtifact("encoder.int8.onnx", "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-canary-180m-flash-en-es-de-fr-int8/resolve/9077164e0d3dd1d5353743e89ceaa1d3a770838c/encoder.int8.onnx", 132678643L, "7a75b4e2a5857a6dcc0819503bbe3fad66943db4a3ccf21d3f27c633667d303f"),
                ModelArtifact("decoder.int8.onnx", "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-canary-180m-flash-en-es-de-fr-int8/resolve/9077164e0d3dd1d5353743e89ceaa1d3a770838c/decoder.int8.onnx", 74437848L, "e41a2ab9c0c2fe81a1e8ade5a45fb02a74bc4db7d1f91b89a54a25e2cf79cba2"),
                ModelArtifact("tokens.txt", "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-canary-180m-flash-en-es-de-fr-int8/resolve/9077164e0d3dd1d5353743e89ceaa1d3a770838c/tokens.txt", 53555L, "2dae6fc7815f9640645e0c765522b278ee0cef49b482d91f6913e334628d3e77"),
            ),
            description = "Multilingual English, Spanish, German, and French transcription with punctuation and casing; fast non-autoregressive decoder.",
            sourceUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-canary-180m-flash-en-es-de-fr-int8",
            license = "CC-BY-4.0",
            revision = "9077164e0d3dd1d5353743e89ceaa1d3a770838c",
        ),
        )
    }

    const val TINY_ASR_EN_ID = "tiny-asr-en"

    private fun tinyAsrEn(): ModelSpec {
        val revision = "8f42fbdd60a15d4ed36df49b37322de204d4058f"
        val base = "https://huggingface.co/csukuangfj/sherpa-onnx-tiny-asr-zipformer-en-int8/resolve/$revision"
        return ModelSpec(
            id = TINY_ASR_EN_ID,
            title = "Telegram TinyASR English",
            approxSizeMb = 69,
            layout = ModelLayout.OfflineTransducer(
                encoder = "encoder.int8.onnx",
                decoder = "decoder.int8.onnx",
                joiner = "joiner.int8.onnx",
                tokens = "tokens.txt",
            ),
            languagePolicy = LanguagePolicy.Fixed(ENGLISH_LANGUAGE, "English"),
            artifacts = listOf(
                ModelArtifact("encoder.int8.onnx", "$base/encoder.int8.onnx", 63834398L, "9c82d8d9d8cf6fc7377df6254888208f66ffef330815109b9692cfe762f6be99"),
                ModelArtifact("decoder.int8.onnx", "$base/decoder.int8.onnx", 2132870L, "38e6f0c5732a846c1063dd127b2357603693d92200f2fc1bc5a94097ae793ef4"),
                ModelArtifact("joiner.int8.onnx", "$base/joiner.int8.onnx", 2693519L, "a06e5673e0348647afc8b6fdd3e892bdfa5522f6fc9e36f22dbb7c3b4ee56ce9"),
                ModelArtifact("tokens.txt", "$base/tokens.txt", 43879L, "b3dccad9f3e6f492c76e189dd3d01086126e47ad5d41537ba2c12e6c73243630"),
            ),
            description = "Compact English Zipformer transducer from Telegram TinyASR. Requires sherpa-onnx with TinyASR support (newer than v2.0.4).",
            sourceUrl = "https://huggingface.co/TelegramMessenger/TinyASR",
            license = "GPL-3.0 (upstream main Apache-2.0)",
            revision = revision,
        )
    }

    private fun whisper(id: String, title: String, sizeMb: Int, multilingual: Boolean): ModelSpec {
        val encoder = "$id-encoder.int8.onnx"
        val decoder = "$id-decoder.int8.onnx"
        val tokens = "$id-tokens.txt"
        // Pinned to a commit and verified by size + SHA-256, like the other models:
        // "main" could change under existing users, and weights feed a native parser.
        val pin = WHISPER_PINS.getValue(id)
        val base = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-$id/resolve/${pin.revision}"
        return ModelSpec(
            id = id,
            title = title,
            approxSizeMb = sizeMb,
            layout = ModelLayout.Whisper(encoder, decoder, tokens),
            languagePolicy = if (multilingual) {
                LanguagePolicy.Selectable(languageOptions.map { it.code })
            } else {
                LanguagePolicy.Fixed(ENGLISH_LANGUAGE, "English")
            },
            artifacts = listOf(
                ModelArtifact(encoder, "$base/$encoder", pin.encoder.first, pin.encoder.second),
                ModelArtifact(decoder, "$base/$decoder", pin.decoder.first, pin.decoder.second),
                ModelArtifact(tokens, "$base/$tokens", pin.tokens.first, pin.tokens.second),
            ),
            description = if (multilingual) "Multilingual transcription in native scripts." else "English transcription.",
            sourceUrl = "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-$id",
            license = "MIT",
            revision = pin.revision,
        )
    }

    /** Commit, then (size, SHA-256) of encoder, decoder and tokens, from the Hugging Face API. */
    private class WhisperPin(
        val revision: String,
        val encoder: Pair<Long, String>,
        val decoder: Pair<Long, String>,
        val tokens: Pair<Long, String>,
    )

    private val WHISPER_TOKENS_EN = 835554L to "306cd27f03c1a714eca7108e03d66b7dc042abe8c258b44c199a7ed9838dd930"
    private val WHISPER_PINS = mapOf(
        "tiny.en" to WhisperPin(
            "d026532c022fa99fd789d6b32446a1df7b6bfc43",
            12937772L to "0ce578b827c94a961aacb8fa14b02f096504b337e5c94be37c36238cbe3e8bc6",
            89853865L to "06c0e6ff6348d427e51839219d1c886c18cfdf411e629e33f5e1679bff9c1527",
            WHISPER_TOKENS_EN,
        ),
        "base.en" to WhisperPin(
            "59eea950fc76df2453efb57e6c0fd334548e8ffe",
            29120534L to "ef6b936f4c9b1d90a3b68634b60c4ed8576b26172b33c2535ec0e933c9edb823",
            130669978L to "f7162ad6db2dbef16cfaeaa7f945b9d7dd9c1b8d472f6aca82f2273d185e4d41",
            WHISPER_TOKENS_EN,
        ),
        "small.en" to WhisperPin(
            "d9533f69affd85061aee349af7fea5cb2996dbbe",
            112442483L to "8bdac288f369aa94ee2194059238c465ed82ea9d47ee8fa4a8c0a891873e462f",
            262223042L to "710ccf890e10f3faa15f51ec346081a2723c9f3adb6e4da81c6573a5a6f877fb",
            WHISPER_TOKENS_EN,
        ),
        "small" to WhisperPin(
            "8f3c18b358db4d1f2fc1eae49d75cd20989e4309",
            112442483L to "4cbe7b22fa9026b843b60a68640c747de05bafb1a11b57edc0e66c232d9f33a9",
            262226114L to "acad50b5c782696e91b55914cc5ab4f756f1532f76e22aa6fc615f39fb69a8ee",
            816730L to "b34b360dbb493e781e479794586d661700670d65564001f23024971d1f2fa126",
        ),
    )


    const val NEMOTRON_STREAMING_ID = "nemotron-streaming-en-0.6b"

    /**
     * NVIDIA Nemotron Speech Streaming 0.6B (int8, 560 ms chunks), the sherpa-onnx
     * export mirrored by the sherpa-onnx maintainer. Live dictation: words appear
     * while speaking, with punctuation and capitals. Measured on a Tensor G2 phone
     * (2 threads): 2.8x faster than real time, <=230 ms per chunk.
     */
    private fun nemotronStreaming(): ModelSpec {
        val revision = "52056fdc070914a48dcd68b31b44d6a6f5b85902"
        val base = "https://huggingface.co/csukuangfj2/sherpa-onnx-nemotron-speech-streaming-en-0.6b-560ms-int8-2026-04-25/resolve/$revision"
        return ModelSpec(
            id = NEMOTRON_STREAMING_ID,
            title = "Nemotron Streaming 0.6B EN (live)",
            approxSizeMb = 663,
            layout = ModelLayout.StreamingTransducer(
                encoder = "encoder.int8.onnx",
                decoder = "decoder.int8.onnx",
                joiner = "joiner.int8.onnx",
                tokens = "tokens.txt",
            ),
            languagePolicy = LanguagePolicy.Fixed(ENGLISH_LANGUAGE, "English"),
            artifacts = listOf(
                ModelArtifact("encoder.int8.onnx", "$base/encoder.int8.onnx", 652916849L, "7d932213491ad355c6e5576705dc3494731a52af87d7a1b954559340147909d8"),
                ModelArtifact("decoder.int8.onnx", "$base/decoder.int8.onnx", 7257753L, "0be9702c2f427a2b6bb241d298e0d3836a558de1f5b9fd3018f1cce6e2b3fa98"),
                ModelArtifact("joiner.int8.onnx", "$base/joiner.int8.onnx", 1735862L, "a35eac38a22ebceb04d230ed7afe0d68f446ba6914a036b97f14fece95967e23"),
                ModelArtifact("tokens.txt", "$base/tokens.txt", 8952L, "dc0b4584ab2e4ddbf888425c076c61b736e7356a015250db7d307e6f1a8188ff"),
            ),
            description = "Live English dictation: text appears as you speak, with punctuation and capitals. Large download; loads when the keyboard opens.",
            sourceUrl = "https://huggingface.co/nvidia/nemotron-speech-streaming-en-0.6b",
            license = "NVIDIA Open Model License",
            revision = revision,
        )
    }

    /**
     * Languages the shipped multilingual Whisper models accept: the 99 codes of
     * the `all_language_codes` ONNX metadata of the exported models, sorted by
     * display name after auto-detect. `yue` (Cantonese) is large-v3-only and is
     * rejected by tiny/base/small, so it is deliberately absent; it stays
     * reachable through auto-detect on models that support it.
     */
    val languageOptions: List<LanguageOption> = listOf(
        LanguageOption(AUTO_LANGUAGE, "Auto-detect"),
        LanguageOption("af", "Afrikaans"),
        LanguageOption("sq", "Albanian"),
        LanguageOption("am", "Amharic"),
        LanguageOption("ar", "Arabic"),
        LanguageOption("hy", "Armenian"),
        LanguageOption("as", "Assamese"),
        LanguageOption("az", "Azerbaijani"),
        LanguageOption("ba", "Bashkir"),
        LanguageOption("eu", "Basque"),
        LanguageOption("be", "Belarusian"),
        LanguageOption("bn", "Bengali"),
        LanguageOption("bs", "Bosnian"),
        LanguageOption("br", "Breton"),
        LanguageOption("bg", "Bulgarian"),
        LanguageOption("ca", "Catalan"),
        LanguageOption("zh", "Chinese"),
        LanguageOption("hr", "Croatian"),
        LanguageOption("cs", "Czech"),
        LanguageOption("da", "Danish"),
        LanguageOption("nl", "Dutch"),
        LanguageOption("en", "English"),
        LanguageOption("et", "Estonian"),
        LanguageOption("fo", "Faroese"),
        LanguageOption("fi", "Finnish"),
        LanguageOption("fr", "French"),
        LanguageOption("gl", "Galician"),
        LanguageOption("ka", "Georgian"),
        LanguageOption("de", "German"),
        LanguageOption("el", "Greek"),
        LanguageOption("gu", "Gujarati"),
        LanguageOption("ht", "Haitian Creole"),
        LanguageOption("ha", "Hausa"),
        LanguageOption("haw", "Hawaiian"),
        LanguageOption("he", "Hebrew"),
        LanguageOption("hi", "Hindi"),
        LanguageOption("hu", "Hungarian"),
        LanguageOption("is", "Icelandic"),
        LanguageOption("id", "Indonesian"),
        LanguageOption("it", "Italian"),
        LanguageOption("ja", "Japanese"),
        LanguageOption("jw", "Javanese"),
        LanguageOption("kn", "Kannada"),
        LanguageOption("kk", "Kazakh"),
        LanguageOption("km", "Khmer"),
        LanguageOption("ko", "Korean"),
        LanguageOption("lo", "Lao"),
        LanguageOption("la", "Latin"),
        LanguageOption("lv", "Latvian"),
        LanguageOption("ln", "Lingala"),
        LanguageOption("lt", "Lithuanian"),
        LanguageOption("lb", "Luxembourgish"),
        LanguageOption("mk", "Macedonian"),
        LanguageOption("mg", "Malagasy"),
        LanguageOption("ms", "Malay"),
        LanguageOption("ml", "Malayalam"),
        LanguageOption("mt", "Maltese"),
        LanguageOption("mi", "Maori"),
        LanguageOption("mr", "Marathi"),
        LanguageOption("mn", "Mongolian"),
        LanguageOption("my", "Myanmar"),
        LanguageOption("ne", "Nepali"),
        LanguageOption("no", "Norwegian"),
        LanguageOption("nn", "Nynorsk"),
        LanguageOption("oc", "Occitan"),
        LanguageOption("ps", "Pashto"),
        LanguageOption("fa", "Persian"),
        LanguageOption("pl", "Polish"),
        LanguageOption("pt", "Portuguese"),
        LanguageOption("pa", "Punjabi"),
        LanguageOption("ro", "Romanian"),
        LanguageOption("ru", "Russian"),
        LanguageOption("sa", "Sanskrit"),
        LanguageOption("sr", "Serbian"),
        LanguageOption("sn", "Shona"),
        LanguageOption("sd", "Sindhi"),
        LanguageOption("si", "Sinhala"),
        LanguageOption("sk", "Slovak"),
        LanguageOption("sl", "Slovenian"),
        LanguageOption("so", "Somali"),
        LanguageOption("es", "Spanish"),
        LanguageOption("su", "Sundanese"),
        LanguageOption("sw", "Swahili"),
        LanguageOption("sv", "Swedish"),
        LanguageOption("tl", "Tagalog"),
        LanguageOption("tg", "Tajik"),
        LanguageOption("ta", "Tamil"),
        LanguageOption("tt", "Tatar"),
        LanguageOption("te", "Telugu"),
        LanguageOption("th", "Thai"),
        LanguageOption("bo", "Tibetan"),
        LanguageOption("tr", "Turkish"),
        LanguageOption("tk", "Turkmen"),
        LanguageOption("uk", "Ukrainian"),
        LanguageOption("ur", "Urdu"),
        LanguageOption("uz", "Uzbek"),
        LanguageOption("vi", "Vietnamese"),
        LanguageOption("cy", "Welsh"),
        LanguageOption("yi", "Yiddish"),
        LanguageOption("yo", "Yoruba"),
    )

    fun byId(id: String): ModelSpec? = entries.find { it.id == id }


}
