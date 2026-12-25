#!/usr/bin/env bash
# Puts Robolectric's Android jars in ~/.m2 before the tests start. Fetched by Robolectric in the middle of a run, a
# second Android version fails with a certificate error, because the first one has already replaced Java's TLS.
# The versions are the ones the tests' @Config(sdk = ...) use with Robolectric 4.14.1.
set -euo pipefail
repo=https://maven-central.storage-download.googleapis.com/maven2/org/robolectric/android-all-instrumented
for v in 8.0.0_r4-robolectric-r1-i7 14-robolectric-10818077-i7 15-robolectric-12650502-i7; do
  dir="$HOME/.m2/repository/org/robolectric/android-all-instrumented/$v"
  mkdir -p "$dir"
  for ext in pom jar; do
    file="android-all-instrumented-$v.$ext"
    [ -f "$dir/$file" ] && continue
    curl -sSfL --retry 4 --retry-all-errors -o "$dir/$file.part" "$repo/$v/$file"
    curl -sSfL --retry 4 --retry-all-errors -o "$dir/$file.sha512" "$repo/$v/$file.sha512"
    echo "$(cut -c1-128 "$dir/$file.sha512")  $dir/$file.part" | sha512sum -c --quiet -
    mv "$dir/$file.part" "$dir/$file"
  done
done
