#!/bin/sh
# What changed between two commits, as Play's release notes: one line per
# commit subject, without the PR numbers, cut to the 500 characters Play
# accepts per language and saying how many were left out.
#
#   scripts/release-notes.sh <since> [<until>]
set -eu

SINCE="$1"
UNTIL="${2:-HEAD}"
LIMIT=500

git log --no-merges --format=%s "$SINCE..$UNTIL" |
  sed -E 's/ \(#[0-9]+\)//g' |
  awk -v limit="$LIMIT" '
    { line[NR] = "• " $0 }
    END {
      out = ""
      for (i = 1; i <= NR; i++) {
        more = NR - i
        next_out = (out == "" ? "" : out "\n") line[i]
        tail = (more > 0) ? "\n…and " more " more" : ""
        if (length(next_out tail) > limit) break
        out = next_out
      }
      if (i <= NR) out = (out == "" ? "" : out "\n") "…and " (NR - i + 1) " more"
      printf "%s", out
    }'
