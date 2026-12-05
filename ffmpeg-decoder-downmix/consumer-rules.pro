# Consumer R8 rules for the FFmpeg decoder module, applied to any app that minifies.
# The app also keeps androidx.media3.** wholesale; these rules keep the decoder
# working even if that broad rule is narrowed later.

# JNI entry points: Java_androidx_media3_decoder_ffmpeg_{FfmpegLibrary,FfmpegAudioDecoder}_*.
-keepclasseswithmembernames,includedescriptorclasses class androidx.media3.decoder.ffmpeg.** {
    native <methods>;
}

# JNI_OnLoad (ffmpeg_jni.cc) does FindClass("androidx/media3/decoder/ffmpeg/FfmpegAudioDecoder")
# and GetMethodID("growOutputBuffer",
# "(Landroidx/media3/decoder/SimpleDecoderOutputBuffer;I)Ljava/nio/ByteBuffer;").
# growOutputBuffer is private and only called from native code; if the lookup fails,
# JNI_OnLoad returns -1 and the decoder library never loads.
-keep class androidx.media3.decoder.ffmpeg.FfmpegAudioDecoder {
    native <methods>;
    private java.nio.ByteBuffer growOutputBuffer(androidx.media3.decoder.SimpleDecoderOutputBuffer, int);
}
-keep class androidx.media3.decoder.ffmpeg.FfmpegLibrary {
    native <methods>;
}
# Named in the growOutputBuffer descriptor above.
-keep class androidx.media3.decoder.SimpleDecoderOutputBuffer
