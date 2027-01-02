// What VoxNote needs from macOS and Java does not offer: microphone permission, the share menu, staying awake.
#import <AVFoundation/AVFoundation.h>
#import <Cocoa/Cocoa.h>
#include <jni.h>

#define FN(ret, name) extern "C" JNIEXPORT ret JNICALL Java_com_offlinetranscriber_util_MacNative_##name

static NSString *str(JNIEnv *env, jstring s) {
    const jchar *c = env->GetStringChars(s, nullptr);
    NSString *r = [NSString stringWithCharacters:c length:env->GetStringLength(s)];
    env->ReleaseStringChars(s, c);
    return r;
}

// 0 not asked yet, 1 not allowed on this Mac, 2 refused, 3 allowed
FN(jint, micStatus)(JNIEnv *, jclass) { return jint([AVCaptureDevice authorizationStatusForMediaType:AVMediaTypeAudio]); }

// Shows macOS's question and waits for the answer; not to be called on the main thread.
FN(jboolean, askForMic)(JNIEnv *, jclass) {
    __block BOOL ok = NO;
    dispatch_semaphore_t done = dispatch_semaphore_create(0);
    [AVCaptureDevice requestAccessForMediaType:AVMediaTypeAudio completionHandler:^(BOOL granted) { ok = granted; dispatch_semaphore_signal(done); }];
    dispatch_semaphore_wait(done, DISPATCH_TIME_FOREVER);
    return ok;
}

// People read the screen without touching the Mac: no screen saver, no sleep, no slowing down in the background.
FN(void, setAwake)(JNIEnv *, jclass, jboolean on) {
    static id<NSObject> activity = nil;
    BOOL wanted = on;
    dispatch_async(dispatch_get_main_queue(), ^{
        if (wanted && !activity)
            activity = [[NSProcessInfo processInfo] beginActivityWithOptions:NSActivityUserInitiated | NSActivityIdleDisplaySleepDisabled reason:@"Live transcription"];
        else if (!wanted && activity) { [[NSProcessInfo processInfo] endActivity:activity]; activity = nil; }
    });
}

// macOS's share menu (Mail, Messages, AirDrop, Notes ...) for files, or for a text when there are none.
FN(void, share)(JNIEnv *env, jclass, jobjectArray paths, jstring text) {
    NSMutableArray *items = [NSMutableArray array];
    for (jsize i = 0, n = env->GetArrayLength(paths); i < n; i++) {
        jstring p = (jstring)env->GetObjectArrayElement(paths, i);
        [items addObject:[NSURL fileURLWithPath:str(env, p)]];
        env->DeleteLocalRef(p);
    }
    if (items.count == 0 && text) [items addObject:str(env, text)];
    dispatch_async(dispatch_get_main_queue(), ^{
        NSWindow *w = NSApp.mainWindow ?: NSApp.keyWindow ?: NSApp.windows.firstObject;
        NSView *v = w.contentView;
        if (!v || items.count == 0) return;
        static NSSharingServicePicker *picker;   // must outlive the menu
        picker = [[NSSharingServicePicker alloc] initWithItems:items];
        [picker showRelativeToRect:NSMakeRect(NSMidX(v.bounds), NSMidY(v.bounds), 1, 1) ofView:v preferredEdge:NSRectEdgeMinY];
    });
}
