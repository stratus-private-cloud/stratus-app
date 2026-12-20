#!/bin/sh
# The release notes of the version version.properties names, checked: one file
# per version code under fastlane/metadata, where F-Droid reads it, and the
# text Play is sent, so the two stores say the same thing about one version
# (stratus-app#288). Prints the file's path.
#
# Both stores take 500 characters and no more.
set -eu

cd "$(dirname "$0")/.."
code="$(sed -n 's/^versionCode=//p' version.properties)"
notes="fastlane/metadata/android/en-US/changelogs/$code.txt"
LIMIT=500

if [ ! -s "$notes" ]; then
    echo "version code $code has no release notes: write $notes" >&2
    exit 1
fi
# Without the newline the file ends in, which neither store is sent.
length="$(printf %s "$(cat "$notes")" | LC_ALL=C.UTF-8 wc -m)"
if [ "$length" -gt "$LIMIT" ]; then
    echo "$notes is $length characters and the stores take $LIMIT" >&2
    exit 1
fi
echo "$notes"
