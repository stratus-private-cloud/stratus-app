#!/usr/bin/env bash
# Builds the app the way F-Droid will: `fdroid build` of the recipe in fdroid/,
# inside F-Droid's own buildserver image, following the build job of
# fdroiddata's .gitlab-ci.yml. It builds the commit the recipe names and not
# the checkout, so it answers "does F-Droid get an APK out of that tag".
#
# Run by .github/workflows/fdroid.yml; the image is x86 only.
set -eo pipefail

appid=dev.stratus.app
recipe="$PWD/fdroid/$appid.yml"
out="$PWD/fdroid-out"
code="$(sed -n 's/^CurrentVersionCode: //p' "$recipe")"

source /etc/profile.d/bsenv.sh
export ANDROID_HOME=/opt/android-sdk

apt-get update -q
apt-get install -qy sudo openjdk-21-jdk-headless
update-alternatives --set java /usr/lib/jvm/java-21-openjdk-amd64/bin/java
sdkmanager "platform-tools" "build-tools;31.0.0"

rm -rf "$fdroidserver"
git clone -q --depth 1 https://gitlab.com/fdroid/fdroidserver.git "$fdroidserver"
git -C "$home_vagrant/gradlew-fdroid" pull -q

for d in metadata build tmp unsigned logs .android .gradle; do
    mkdir -p "$home_vagrant/$d"
done
cp "$recipe" "$home_vagrant/metadata/"
chown -R vagrant "$home_vagrant"

export GRADLE_USER_HOME="$home_vagrant/.gradle"
fdroid="sudo --preserve-env --user vagrant
    env PATH=$fdroidserver:$(sudo --user vagrant -i printenv PATH)
    env PYTHONPATH=$fdroidserver:$fdroidserver/examples
    env PYTHONUNBUFFERED=true
    env HOME=$home_vagrant
    fdroid"

cd "$home_vagrant"
# --on-server removes sudo when it is done, so this comes last.
(unset CI; $fdroid build --verbose --test --refresh-scanner --on-server --no-tarball "$appid:$code")

mkdir -p "$out"
cp "$home_vagrant"/tmp/*.apk "$home_vagrant"/unsigned/*.apk "$out"/ 2>/dev/null || true
ls -l "$out"
test -n "$(ls "$out"/*.apk 2>/dev/null)"
