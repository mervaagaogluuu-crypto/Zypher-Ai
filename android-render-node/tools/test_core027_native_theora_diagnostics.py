from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app" / "src" / "main"
CPP = (APP / "cpp" / "theora_decoder_jni.cpp").read_text(encoding="utf-8")
KOTLIN = APP / "java" / "studio" / "zypher" / "rendernode" / "TheoraDecoder.kt"
SERVICE = (APP / "java" / "studio" / "zypher" / "rendernode" / "OnDeviceVideoTrainingService.kt").read_text(encoding="utf-8")
KOTLIN_TEXT = KOTLIN.read_text(encoding="utf-8")

checks = {
    "Native decoder reports file-open and libogg initialization errors": "Theora-Datei konnte nativ nicht geöffnet werden" in CPP and "libogg konnte den Synchronisationspuffer nicht initialisieren" in CPP,
    "Native decoder exposes page, stream, packet, header and frame failure counters": all(token in CPP for token in ["pageCount", "packetCount", "headerErrors", "decoderAllocErrors", "packetDecodeErrors", "decodedFrames", "ycbcrErrors", "rgbErrors"]),
    "Fewer than two decoded frames returns a concrete native diagnostic": "lieferte weniger als zwei Frames" in CPP and "throwJavaError(env, detail.str())" in CPP,
    "JNI frame references are global, released after use, and array allocation/copy failures are handled": "NewGlobalRef(frame)" in CPP and "DeleteGlobalRef" in CPP and "DeleteLocalRef(frames[slot])" not in CPP and "if (!byteArrayClass)" in CPP and "if (!result)" in CPP and "if (env->ExceptionCheck()) { copyFailed = true; break; }" in CPP,
    "Theora YCbCr planes, row strides and crop bounds are checked before RGB reads": all(token in CPP for token in ["yuv[0].width", "yuv[1].height", "yuv[0].stride < yuv[0].width", "yuv[2].stride < yuv[2].width", "cCol >= yuv[2].width", "cropX + sourceWidth"]),
    "Kotlin preserves native exception details for the inventory report": "nativeDecodeFrames" in KOTLIN_TEXT and "Theora-Softwaredecoder konnte den Ogg-Stream nicht öffnen" in KOTLIN_TEXT,
    "Inventory records the native decoder exception and requires two actual frames": "nativeTheoraDecodeError" in SERVICE and "decodedFrames.size >= 2" in SERVICE,
    "Internet Archive Ogg MIME types are accepted for content sniffing": all(token in SERVICE for token in ['"application/ogg"', '"application/x-ogg"', '"audio/ogg"', '".ogv"']),
    "Web downloads persist response diagnostics before MIME rejection and retain failures": all(token in SERVICE for token in ['"last_download_http"', '"last_download_mime"', '"last_download_final_url"', '"last_download_bytes"', '"last_download_declared_bytes"', '"last_download_error"', '"last_download_exception"']) and "connection.errorStream" in SERVICE and "ByteArray(512)" in SERVICE,
    "Every HTTP redirect is manually validated before the next request": "openValidatedVideoConnection(rawUrl, resumeOffset)" in SERVICE and "private fun openValidatedVideoConnection(rawUrl: String, rangeStart: Long = 0L)" in SERVICE and "instanceFollowRedirects = false" in SERVICE and "redirects >= 5" in SERVICE and "isPrivateNetworkHost(nextHost)" in SERVICE,
    "Source diagnostic UI displays HTTP, MIME, final URL, declared and received bytes plus exception": all(token in (APP / "java" / "studio" / "zypher" / "rendernode" / "MainActivity.kt").read_text(encoding="utf-8") for token in ['"HTTP-Status: "', '"Antwort-MIME: "', '"Finale URL: "', '"Deklarierte Bytes: "', '"Download-Ausnahme: "', '"Download-Fehler: "']),
    "Source diagnostics displays recent individual failures rather than only a count": all(token in (APP / "java" / "studio" / "zypher" / "rendernode" / "MainActivity.kt").read_text(encoding="utf-8") for token in ['failures.length() - 10', 'failure.optString("title"', 'failure.optString("error"', 'Keine einzelnen Quellenfehler gespeichert.']),
    "Ogg remains blocked until native Theora decoding is verified": 'optBoolean("nativeTheoraDecodeVerified", false) == true' in SERVICE,
    "Ogg scan reports read, parse offsets and both read/page/scan limits": all(token in SERVICE for token in ['"bytesScanned"', '"fileBytes"', '"requestedBytes"', '"readCalls"', '"readError"', '"parseOffsetBytes"', '"pageLimitReached"', '"scanLimitBytes"', '"scanLimitReached"']),
    "Video inventory exposes Ogg read counts, parser offset and read errors": all(token in (APP / "java" / "studio" / "zypher" / "rendernode" / "MainActivity.kt").read_text(encoding="utf-8") for token in ['"Lesevorgang: "', 'Parserposition: ', '"Ogg-Lesefehler: "']),
    "Ogg scan cannot report complete after a read or parser limit": '"complete", completeRead && readError.isBlank() && parseComplete && streams.length() > 0 && !scanLimitReached' in SERVICE and "val pageLimitReached = pages >= 10000 && parseOffset < data.size" in SERVICE,
    "Ogg scan uses one bounded allocation and detects zero-byte read stalls": "val readBuffer = ByteArray(requestedBytes.toInt())" in SERVICE and "readError = \"Dateistream lieferte unerwartet 0 Bytes" in SERVICE and "val output = java.io.ByteArrayOutputStream()" not in SERVICE[SERVICE.index("private fun inspectOggLogicalStreams"):SERVICE.index("private fun detectVideoContainer")],
}
failed = [name for name, passed in checks.items() if not passed]
for name, passed in checks.items():
    print(("PASS" if passed else "FAIL") + " · " + name)
if failed:
    raise SystemExit("Core 0.27 native Theora diagnostics contract failed: " + "; ".join(failed))
print(f"Core 0.27 native Theora diagnostics contract PASS · {len(checks)} checks")
