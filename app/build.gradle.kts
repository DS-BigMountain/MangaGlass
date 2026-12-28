import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

plugins { id("com.android.application") }

android {
    namespace = "com.mangaglass.app"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.mangaglass.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 18
        versionName = "V1.6.3"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildTypes {
        debug { ndk { abiFilters += listOf("arm64-v8a", "x86_64") } }
        release { isMinifyEnabled = false; isDebuggable = false; ndk { abiFilters += "arm64-v8a" } }
    }
    lint { abortOnError = true }
    androidResources { noCompress += listOf("onnx") }
}

data class OcrModelAsset(val name: String, val sha256: String, val urls: List<String>)

val fetchOcrModels by tasks.registering {
    val modelsDir = layout.projectDirectory.dir("src/main/assets/models").asFile
    val rapid = "https://www.modelscope.cn/models/RapidAI/RapidOCR/resolve/v3.10.0/onnx/PP-OCRv5"
    val mangaRev = "d65838996a00ef6b1c73ca3a700d7a8c5fbbef8a"
    val mangaBase = "https://huggingface.co/Kellenok/PP-OCRv6_manga/resolve/$mangaRev"
    val mangaMirror = "https://hf-mirror.com/Kellenok/PP-OCRv6_manga/resolve/$mangaRev"
    val assets = listOf(
        OcrModelAsset("det.onnx", "4D97C44A20D30A81AAD087D6A396B08F786C4635742AFC391F6621F5C6AE78AE", listOf("$rapid/det/ch_PP-OCRv5_det_mobile.onnx")),
        OcrModelAsset("rec-ja.onnx", "5825FC7EBF84AE7A412BE049820B4D86D77620F204A041697B0494669B1742C5", listOf("$rapid/rec/ch_PP-OCRv5_rec_mobile.onnx")),
        OcrModelAsset("rec-en.onnx", "C3461ADD59BB4323ECBA96A492AB75E06DDA42467C9E3D0C18DB5D1D21924BE8", listOf("$rapid/rec/en_PP-OCRv5_rec_mobile.onnx")),
        OcrModelAsset("rec-ko.onnx", "CD6E2EA50F6943CA7271EB8C56A877A5A90720B7047FE9C41A2E541A25773C9B", listOf("$rapid/rec/korean_PP-OCRv5_rec_mobile.onnx")),
        OcrModelAsset("cls.onnx", "7D3C02EF6C7DA8AE08B4347CC7695B2081AAE68C325D64375724ECF39C99E743", listOf("$rapid/cls/ch_PP-LCNet_x1_0_textline_ori_cls_server.onnx")),
        OcrModelAsset("manga_det.onnx", "97C434AE8DEAAD83513FB132B605D5085A3AF8FFAC2CB15E2AA096815C206172", listOf("$mangaBase/det/manga_det.onnx", "$mangaMirror/det/manga_det.onnx")),
        OcrModelAsset("manga_rec.onnx", "5288BD221A9A047C6B7D1FF56BB98DE8C875FB613DF98EBE8754946448BDA540", listOf("$mangaBase/rec/manga_rec.onnx", "$mangaMirror/rec/manga_rec.onnx")),
        OcrModelAsset("ppocrv6_dict.txt", "4F0F8971ECB95E3A4D278985D6EAAC154413E81FDA0B4C941DB17389580E9E9B", listOf("$mangaBase/ppocrv6_dict.txt", "$mangaMirror/ppocrv6_dict.txt")),
    )
    doLast {
        fun sha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(65536)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02X".format(it) }
        }
        fun downloadWithRedirects(url: String, dest: File) {
            var current = url
            repeat(6) {
                val conn = (URI(current).toURL().openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 20000
                    readTimeout = 120000
                }
                val code = conn.responseCode
                if (code in 300..399) {
                    val loc = conn.getHeaderField("Location") ?: error("Redirect without Location: $current")
                    current = URI(current).resolve(loc).toString()
                    conn.disconnect()
                    return@repeat
                }
                if (code !in 200..299) {
                    conn.disconnect()
                    error("HTTP $code downloading $current")
                }
                conn.inputStream.use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                }
                conn.disconnect()
                return
            }
            error("Too many redirects downloading $url")
        }
        modelsDir.mkdirs()
        for (asset in assets) {
            val target = File(modelsDir, asset.name)
            if (target.isFile && sha256(target) == asset.sha256) continue
            val tmp = File(modelsDir, "${asset.name}.download")
            var lastErr: Throwable? = null
            var ok = false
            for (u in asset.urls) {
                try {
                    downloadWithRedirects(u, tmp)
                    ok = true
                    break
                } catch (t: Throwable) {
                    lastErr = t
                    tmp.delete()
                }
            }
            if (!ok) throw GradleException("Failed to download ${asset.name}", lastErr)
            val actual = sha256(tmp)
            if (actual != asset.sha256) {
                tmp.delete()
                throw GradleException("SHA-256 mismatch for ${asset.name}: expected ${asset.sha256}, got $actual")
            }
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}

tasks.named("preBuild") { dependsOn(fetchOcrModels) }

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.31.1")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
