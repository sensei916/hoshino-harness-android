#!/usr/bin/env bash
set -euo pipefail
# Zig 0.14.1, LLVM wasm-ld, generated parser from the MIT tree-sitter-glsl npm package.
root="$(cd "$(dirname "$0")/.." && pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf -- "$tmp"' EXIT
cd "$tmp"
curl -fsSL 'https://registry.npmjs.org/tree-sitter-glsl/-/tree-sitter-glsl-0.2.0.tgz' -o source.tgz
echo '4249911ea0c881c785588e205c13b93b777f90c8d1eeec07f3d8fc15265805b9  source.tgz' | sha256sum -c -
tar xzf source.tgz package/LICENSE package/src
zig cc -target wasm32-wasi -O3 -fPIC -c -Ipackage/src package/src/parser.c -o glsl.o
zig wasm-ld -shared --no-entry --export=tree_sitter_glsl --allow-undefined glsl.o -o tree-sitter-glsl.wasm
echo '353631c6c8486fa6deb6bdd5f08fe065ab4662d9432d5ef01bf392830f88e24c  tree-sitter-glsl.wasm' | sha256sum -c -
install -m 0644 tree-sitter-glsl.wasm "$root/plugins/hoshino-code-intel/"
install -m 0644 package/LICENSE "$root/licenses/tree-sitter-glsl-LICENSE"
