# LinuxBox 混淆规则
#
# 本项目没有反射，也没有 JNI：QEMU 是 assets 里的外部可执行文件，不参与混淆。
# 需要保住的只有三类：manifest 引用的入口、JSON 字段、崩溃栈里的类名方法名。

-keepattributes Signature, InnerClasses, EnclosingMethod, *Annotation*, Exceptions

# MainActivity 由 manifest 引用，AGP 会自动 keep；显式写明，避免后续开 minify 时踩空。
-keep class com.fzyx.linuxbox.MainActivity { <init>(...); }

# 日志提交走 org.json 动态拼字段，混淆器看不懂字符串键，整包留住。
-keep class org.json.** { *; }

# 崩溃栈要能读出类名和方法名，否则传回来的日志是一堆 a.b.c。
-keepnames class com.fzyx.linuxbox.** { *; }
