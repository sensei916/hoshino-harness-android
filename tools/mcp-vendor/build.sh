#!/bin/sh
# 重打 plugins/hoshino-mcp/vendor/mcp-sdk.js：官方 @modelcontextprotocol/sdk 客户端部分 → 单文件纯 JS（无原生依赖，许可证注释保留在文件末尾）。
# 用法：sh tools/mcp-vendor/build.sh [sdk 版本，默认 1.32.2]
set -e
V=${1:-1.32.2}; HERE=$(cd "$(dirname "$0")" && pwd); W=$(mktemp -d)
cd "$W" && echo '{"private":true,"type":"module"}' > package.json && npm i --no-audit --no-fund "@modelcontextprotocol/sdk@$V" esbuild@0.25 >/dev/null
cp "$HERE/entry.mjs" . && npx esbuild entry.mjs --bundle --platform=node --format=esm --target=node20 --legal-comments=eof \
  --banner:js="import {createRequire as __cr} from 'node:module';const require=__cr(import.meta.url);" --outfile="$HERE/../../plugins/hoshino-mcp/vendor/mcp-sdk.js"
# 重打后同步 plugins/hoshino-mcp/vendor/THIRD_PARTY_LICENSES.txt 与 mcp-sdk.js 首行的版本注释。
echo "rebuilt with @modelcontextprotocol/sdk@$V"
