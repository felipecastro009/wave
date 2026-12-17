#!/bin/sh
set -eu

project_dir=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
wrapper_jar="$project_dir/gradle/wrapper/gradle-wrapper.jar"
if [ ! -f "$wrapper_jar" ]; then
    download=$(mktemp "$project_dir/gradle/wrapper/gradle-wrapper.XXXXXX")
    trap 'rm -f "$download"' EXIT HUP INT TERM
    curl --fail --silent --show-error --location --connect-timeout 15 --max-time 90 \
        https://raw.githubusercontent.com/gradle/gradle/v9.4.1/gradle/wrapper/gradle-wrapper.jar \
        --output "$download"
    printf '%s  %s\n' 55243ef57851f12b070ad14f7f5bb8302daceeebc5bce5ece5fa6edb23e1145c "$download" | shasum -a 256 -c -
    mv "$download" "$wrapper_jar"
    trap - EXIT HUP INT TERM
fi
java_cmd=java
if [ -n "${JAVA_HOME:-}" ]; then
    java_cmd="$JAVA_HOME/bin/java"
fi
cd "$project_dir"
exec "$java_cmd" -classpath "$wrapper_jar" org.gradle.wrapper.GradleWrapperMain "$@"
