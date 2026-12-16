#!/usr/bin/env bash
# Builds a OneChat pack for onechat.sh install (README.md, "OneChat model"), on the computer where the model is.
# Runs in Git Bash on Windows or any Linux shell; needs git, tar and sha256sum.
#   onechat-pack.sh --onechat DIR --model DIR --nanochat DIR --platform DIR --version VERSION --out DIR [--ref REF]
#     --onechat   OneChat's repository (its tracked "rpa model" files at REF, default HEAD, are packed: nothing
#                 untracked, so no training data, notes or local runs)
#     --model     the model folder: tokenizer/ and chatsft_checkpoints/<depth>/model_<step>.pt + meta_<step>.json
#     --nanochat  the nanochat code the model was trained with
#     --platform  this repository (the flow schema and docs/llms.txt the model writes against)
#     --version   the pack's name, e.g. 2026-11-26-s8000 (letters, digits, . _ -)
# Writes OUT/ooa-onechat-VERSION.tar.gz and prints its SHA-256: give both to onechat.sh ENV install.
set -euo pipefail
die() { echo "onechat-pack.sh: $*" >&2; exit 1; }
ref=HEAD onechat="" model="" nanochat="" platform="" version="" out=""
while [[ $# -gt 0 ]]; do
    case "$1" in
        --onechat) onechat="$2" ;; --model) model="$2" ;; --nanochat) nanochat="$2" ;; --platform) platform="$2" ;;
        --version) version="$2" ;; --out) out="$2" ;; --ref) ref="$2" ;;
        *) die "unknown option $1" ;;
    esac
    shift 2
done
[[ -n "$onechat" && -n "$model" && -n "$nanochat" && -n "$platform" && -n "$version" && -n "$out" ]] || die "all of --onechat --model --nanochat --platform --version --out are needed"
[[ "$version" =~ ^[0-9A-Za-z][0-9A-Za-z._-]{0,47}$ ]] || die "--version: letters, digits, . _ - only"
[[ -d "$model/tokenizer" && -d "$model/chatsft_checkpoints" ]] || die "$model has no tokenizer/ and chatsft_checkpoints/"
[[ -n "$(find "$model/chatsft_checkpoints" -name 'model_*.pt' -print -quit)" ]] || die "no model_*.pt under $model/chatsft_checkpoints"
[[ -f "$platform/contracts/flow-schema/flow.v1.json" ]] || die "$platform is not this repository"
[[ -d "$nanochat" ]] || die "no nanochat folder $nanochat"

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
p="$work/pack"
mkdir -p "$p/onechat" "$p/nanochat" "$p/model/nanochat_base" "$p/platform/contracts" "$p/platform/docs"
git -C "$onechat" archive --format=tar "$ref" "rpa model" | tar -x -C "$work"
cp -r "$work/rpa model/." "$p/onechat/"
find "$p/onechat" -name '*.ipynb' -delete
# the catalog and examples the model was trained with sit next to its folder (the server's default)
if [[ -d "$p/onechat/sft" ]]; then cp -r "$p/onechat/sft" "$p/model/sft"; fi
tar -C "$nanochat" --exclude=.git --exclude=__pycache__ -cf - . | tar -x -C "$p/nanochat"
cp -r "$model/tokenizer" "$p/model/nanochat_base/"
# only the checkpoint folders, never a broken run kept beside them
cp -r "$model/chatsft_checkpoints" "$p/model/nanochat_base/"
cp -r "$platform/contracts/flow-schema" "$p/platform/contracts/"
if [[ -f "$platform/docs/llms.txt" ]]; then cp "$platform/docs/llms.txt" "$p/platform/docs/"; fi
echo "$version" > "$p/VERSION"
{
    echo "version=$version"
    echo "onechat_ref=$(git -C "$onechat" rev-parse "$ref")"
    echo "platform_ref=$(git -C "$platform" rev-parse HEAD 2>/dev/null || echo unknown)"
    echo "built=$(date -u +%Y-%m-%dT%H:%M:%SZ)"
} > "$p/PACK-INFO"
if [[ -n "$(find "$p" -type l -print -quit)" ]]; then die "the pack would hold links; remove them first"; fi
mkdir -p "$out"
file="$(cd "$out" && pwd)/ooa-onechat-$version.tar.gz"
tar -C "$p" -czf "$file" .
sum="$(sha256sum "$file" | cut -d' ' -f1)"
echo "Pack:    $file ($(du -h "$file" | cut -f1))"
echo "SHA-256: $sum"
echo "On the server (as root): onechat.sh ENV install /srv/ooa-cloud/ENV/incoming/$(basename "$file") $sum"
