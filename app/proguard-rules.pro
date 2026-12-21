# Keep the AIDL interface and the root entry point (invoked by app_process via CLASSPATH).
-keep class com.vibecode.mouse.IInputInjector** { *; }
-keep class com.vibecode.mouse.RootInjectorServer { *; }
-keepclassmembers class com.vibecode.mouse.RootInjectorServer {
    public static void main(java.lang.String[]);
}
