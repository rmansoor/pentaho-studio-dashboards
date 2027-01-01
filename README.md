# Studio Dashboards

Pentaho Server plugin (`studio-dashboards`) for grid dashboards: the dashboard editor, the `.xboard` file
type, parameters/prompts with click-to-filter, and server-side dashboard PDFs for schedules and
"Run in background".

## Part of the Studio plugin family

| Plugin | Repo | Owns |
|---|---|---|
| `analytics-studio` | `pentaho-analytics-studio` | Analysis (Analyzer replacement), `.xview`, Studio home page |
| `studio-reporting` | `pentaho-studio-reporting` | Reports (Interactive Reporting replacement), `.xtable`, Pentaho Reporting engine |
| `studio-dashboards` | `pentaho-studio-dashboards` | Dashboards (Dashboard Designer replacement), `.xboard` |

Shared code lives in `pentaho-studio-common` (a Java jar bundled into each plugin's `lib/`, and the
`@studio/common` web package linked as TypeScript source). Build it first:
`cd ../pentaho-studio-common/java && mvn -s ../../maven-config/settings.xml -Dpentaho.lib=… install`
and `cd ../pentaho-studio-common/web && npm install`.

## Build and deploy

```bash
./build.sh            # backend jar + web app -> dist/<plugin> (+ .zip); bundles studio-common
./deploy.sh           # copy into PENTAHO_SYSTEM (default ~/Downloads/pentaho-server/pentaho-solutions/system)
WEB_ONLY=1 ./deploy.sh  # web-only changes: no restart needed
```

`build.sh` reads `PENTAHO_LIB` (default the ~/Downloads/pentaho-server 11.1 install) and detects the
platform and Jackson versions from it. plugin.xml, Spring or jar changes need a server restart.

## Depends on the other Studio plugins at run time

- **Browser:** analysis and KPI widgets call analytics-studio's OLAP API; report widgets and
  "report model column" filters call studio-reporting's Metadata API. The widget views
  (`AnalysisView`, `ReportTable`) come from `@studio/common`.
- **Server (dashboard PDFs):** each widget's document runs in the plugin that owns it through the
  studio-common `PluginTables` contract — beans `xview.tableData` (analytics-studio) and
  `xtable.tableData` (studio-reporting). `GET /pentaho/plugin/studio-dashboards/api/system/status`
  reports which of them are installed (`widgetSources`).

A dashboard still opens without the other plugins; widgets of a missing type show an error.

<!-- CWBA-1318 probe: docs-only change, do not merge -->
