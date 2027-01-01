# The Anthropic SDK ships its own rules. These only silence references to
# desktop-Java classes that do not exist on Android.
-dontwarn java.beans.**
-dontwarn java.lang.management.**
-dontwarn javax.**
# Compile-time-only annotations referenced by the SDK's OpenTelemetry dependency.
-dontwarn com.google.auto.value.**
