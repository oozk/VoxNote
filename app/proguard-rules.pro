# Leave out library code that is never used (most of it icons), and change nothing else: what runs on the phone is
# the code that the tests ran, and error reports stay readable.
-dontobfuscate
-dontoptimize
-keep class com.offlinetranscriber.** { *; }

# JNI entry points and callbacks invoked from native code
-keepclasseswithmembernames,includedescriptorclasses class * { native <methods>; }
-keep class com.offlinetranscriber.engine.WhisperNative { *; }
-keep interface com.offlinetranscriber.engine.NativeSegmentListener { *; }
-keep class * implements com.offlinetranscriber.engine.NativeSegmentListener { *; }
# called from ONNX Runtime's native code
-keep class ai.onnxruntime.** { *; }
