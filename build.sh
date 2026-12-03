#!/usr/bin/env bash
# This build box is IPv6-only: every JVM (gradle, kotlin daemon, javac) must be told,
# otherwise repo lookups die with "Network is unreachable".
export JAVA_TOOL_OPTIONS="-Djava.net.preferIPv6Addresses=true"
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
export ANDROID_HOME=/opt/android-sdk
export ANDROID_SDK_ROOT=/opt/android-sdk
exec /opt/gradle/bin/gradle --no-daemon "$@"
