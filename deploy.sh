#!/usr/bin/env bash
# SPDX-FileCopyrightText: 2026 CrossWalk Data
# SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary
# Copies dist/studio-dashboards into a Pentaho Server's system folder.
# Static web changes are picked up live (WEB_ONLY=1); plugin.xml / spring / jar changes need a server restart.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
SYSTEM="${PENTAHO_SYSTEM:-$HOME/Downloads/pentaho-server/pentaho-solutions/system}"
TARGET="$SYSTEM/studio-dashboards"
if [[ "${WEB_ONLY:-0}" == "1" ]]; then
  rm -rf "$TARGET/resources/web" && mkdir -p "$TARGET/resources" && cp -R "$ROOT/dist/studio-dashboards/resources/web" "$TARGET/resources/"
  echo "Web resources refreshed in $TARGET"
else
  rm -rf "$TARGET" && cp -R "$ROOT/dist/studio-dashboards" "$TARGET"
  echo "Plugin deployed to $TARGET (restart Pentaho Server to load server-side changes)"
fi
