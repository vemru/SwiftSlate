#include <jni.h>

// Step 2 stub: Step 3 adds the llama.cpp load/generate bridge alongside this.
extern "C" JNIEXPORT jboolean JNICALL
Java_com_musheer360swiftslate_api_NativeOnDevice_isAvailable(JNIEnv *, jclass) {
    return JNI_TRUE;
}
