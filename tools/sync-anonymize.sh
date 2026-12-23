#!/bin/sh
# Copies the anonymizer's shared files from the harness (the source of truth): rules, prompts, test corpus.
# Usage: tools/sync-anonymize.sh [path of the harness repository, default ../harness]
set -e
H="${1:-$(dirname "$0")/../../harness}/airanis_harness/anonymize"
D="$(dirname "$0")/../core/src"
cp "$H/rules.json" "$H/prompt.en.txt" "$H/prompt.fr.txt" "$D/main/assets/anonymize/"
cp "$H/corpus.jsonl" "$H/corpus-names.txt" "$(dirname "$0")/../app/src/test/resources/anonymize/"
echo "anonymizer files copied from $H"
