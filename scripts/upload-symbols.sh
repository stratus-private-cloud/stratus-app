#!/usr/bin/env bash
#
# Uploads the debug symbols under a directory to the Sentry project crash
# reports go to, so an iOS stack arrives as Kotlin functions and lines rather
# than addresses.
#
#   SENTRY_AUTH_TOKEN=... SENTRY_DSN=... scripts/upload-symbols.sh <dir>
#
# The organisation and the project are read off the DSN as ids, which the API
# takes in place of slugs, so the one thing to configure beyond the DSN the app
# already has is the token.
set -euo pipefail

dir="${1:?usage: $0 <directory with dSYMs>}"
: "${SENTRY_AUTH_TOKEN:?the upload needs an auth token}"
: "${SENTRY_DSN:?the upload needs the DSN, to know which project}"

# https://<key>@o<org>.ingest.<region>.sentry.io/<project>
org="$(sed -nE 's#^https://[^@]+@o([0-9]+)\..*#\1#p' <<<"$SENTRY_DSN")"
project="${SENTRY_DSN##*/}"
if [ -z "$org" ] || ! [[ "$project" =~ ^[0-9]+$ ]]; then
  echo "not a sentry.io DSN, so the project cannot be read off it" >&2
  exit 1
fi

# The 3.x binary from Sentry's own CDN, pinned, rather than from Homebrew: the
# tap renamed `sentry-cli` to `sentry`, the 4.x CLI, and brew now refuses a
# tap nobody has trusted on the machine. macOS only, which is where dSYMs are.
SENTRY_CLI_VERSION=3.8.4
SENTRY_CLI_SHA256=b13d1efc827ba06b202e539c44e3ba3633b9b3f028e415de3392f320225ed91b
cli="$(mktemp -d)/sentry-cli"
curl -fsSL -o "$cli" "https://downloads.sentry-cdn.com/sentry-cli/$SENTRY_CLI_VERSION/sentry-cli-Darwin-universal"
echo "$SENTRY_CLI_SHA256  $cli" | shasum -a 256 -c -
chmod +x "$cli"

# --include-sources so a frame shows the line around it, which is most of what
# makes a report readable when nobody can attach a debugger to the phone.
"$cli" debug-files upload --include-sources --org "$org" --project "$project" "$dir"
