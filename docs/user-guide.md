# Studio Dashboard: user guide

Studio Dashboard replaces Dashboard Designer. A dashboard puts saved analyses, reports, KPI tiles, filters and text
on a grid. Filters and clicks drive every widget at once, and it prints as a PDF on a schedule. Dashboards are saved
as `.xboard` files.

The other Studio tools have their own guides:

| Tool | What it's for | Guide |
| --- | --- | --- |
| Data access | Connections and datasets | `data-access/docs/user-guide.md` |
| Studio Analysis | Charts and pivot tables on a cube (`.xview`) | `pentaho-analytics-studio/docs/user-guide.md` |
| Studio Report | Table reports on a reporting model (`.xtable`) | `pentaho-studio-reporting/docs/user-guide.md` |
| Studio Dashboard | Dashboards built from analyses and reports (`.xboard`) | this page |

## Starting a dashboard

There are three ways to start:
- In the Helix console (`/pentaho/console`), choose **New → Studio Dashboard**.
- In the classic user console, choose **File → New → Studio Dashboard**.
- Open an existing `.xboard` file from **Files**.

An empty dashboard offers **Start from a cube or model**, which builds a first dashboard for you (see below).
**Import Dashboard Designer file** in the toolbar converts an existing Dashboard Designer dashboard.

![The New menu in the Helix console](images/console-new-menu.png)

## Viewing a dashboard

![A dashboard in view mode: filters, a trend with its insight, and a breakdown](images/dashboard-insights.png)

In view mode:

- **Filters** narrow every widget bound to them. Your choices are kept in the address bar, so a filtered view can be
  bookmarked or shared. **Clear all** in the "Filtered by" bar resets them.
- **Click to filter:** clicking a bar, point or row can set a filter for the whole dashboard. Drag across a chart to
  select a range, or Shift-click to select several points.
- **Drill down and details:** a point's menu can drill down to the next level, or show the rows behind a number in a
  side drawer.
- **Pages** appear as tabs. **Section** headings fold the widgets beneath them, and **containers** group widgets in a
  card or a set of tabs.
- Each widget shows when its data was fetched ("as of 07:05 PM"). It can also show a warning when the data is older than a set age, and
  when the source was last loaded.
- **Period control:** when the dashboard has one, every time-aware widget shows the same period (for example
  "Quarter to date"), optionally compared with the previous period or the same period a year earlier.
- **What-if sliders** change a number that calculated measures use, for example "price +5%".

### Saved views

The bookmark button in the header keeps your own named sets of filters for a dashboard.

![The saved views menu, with a view's own menu open](images/dashboard-saved-views.png)

- **Save the current filters as a view…** saves the filters you have chosen, and the page you are on, under a name.
- Each view has its own menu:
    - **Show this view** applies its filters;
    - **Open the dashboard with this view** makes it your default, so the dashboard opens with those filters;
    - **Copy link** copies the dashboard's address with the view's filters;
    - **Rename…** and **Delete**.
- Views are stored in your own user settings. Other people don't see your views or your default, and each person
  can have a different default on the same dashboard.
- A link that already carries filters (for example one a colleague shared) opens with those filters, not your
  default.

On a phone, widgets stack in one column and the filters move into a **Filters** sheet.

![The same dashboard on a phone](images/dashboard-phone.png)

## Editing a dashboard

Switch to **Edit**. Drag a widget by its title bar and resize it from its corner. The toolbar offers:
- new, open, save and save as;
- undo and redo;
- **Add widget**;
- refresh and data-freshness settings;
- the **Desktop / Tablet / Phone** layout switch;
- a period control;
- import;
- the theme.

![Editing a dashboard](images/dashboard-edit.png)

### Widgets

![The Add widget menu](images/dashboard-add-menu.png)

| Widget | Shows |
| --- | --- |
| Analysis | A saved analysis as a chart or pivot table. "Show as" can override its chart type. |
| Report | A saved report as a table. |
| KPI tiles | One measure, with a comparison (previous period, a year earlier, or a target), a sparkline and status colors. |
| Filter control | A drop-down, list, radio buttons, buttons, check boxes, text, date, date range, relative period, number range or what-if slider. |
| Text | Formatted text. `{parameter}` shows a filter's current value. |
| Pentaho content or web page | Another Pentaho report or an allowed web page. |
| Section heading | A heading that can fold the widgets below it. |
| Container | A card or set of tabs holding its own grid of widgets. |

Open a widget's **Settings** from its menu to set:
- its title and source file;
- which filters it listens to (**Interactions**);
- which filter a click on it sets;
- its own auto-refresh.

For analyses, settings also have **Show as** and the insight switch.

![Widget settings for an analysis, with its insight turned on](images/dashboard-widget-settings.png)

### Layouts for tablets and phones

Tablet and phone layouts are made automatically from the desktop layout, in reading order. To change one, choose
**Tablet** or **Phone** in the toolbar and drag or resize there. From then on that device keeps its own layout, until
you choose **Back to automatic**.

### Pages, sections and containers

- **Add page** creates a page, and the page menu renames, reorders or deletes it. Double-click a tab, or press F2,
  to rename it. Deleting a page moves its widgets to the page beside it.
- A **section heading** folds the widgets below it when viewing. It can start folded.
- A **container** holds widgets in its own grid, as one card or as tabs. Removing a container moves its widgets back
  onto the page.

### Start from a cube or model

**Add widget → Start from a cube or model** builds a first dashboard in one click.

![Starting a dashboard from the SteelWheels cube](images/dashboard-starter-dialog.png)

- **From a cube** you get:
    - filters for small levels (for example Years, Territory and Product Line);
    - KPI tiles compared with a year earlier;
    - a monthly trend;
    - a breakdown by the main dimension;
    - a top 10.
- **From a reporting model** you get:
    - filters for short lists (for example Territory, Status and Product Line);
    - totals by the main text columns;
    - a top 10;
    - the latest rows.

The analyses and reports are saved as normal files beside the dashboard (or in your home folder if the dashboard
isn't saved yet). If the dashboard already has widgets, the starter goes on a new page.

### Ask for a widget

**Add widget → Ask for a widget** builds a widget from a description such as "Sales by territory for the last 4
quarters as a stacked column".
1. Pick the cube or reporting model.
2. Describe the widget.
3. Choose **Build widget**.

The widget is saved as a normal analysis or report and opens with its settings, so you can check it.

![The assistant's settings, which administrators see](images/dashboard-assistant.png)

What to know about the assistant:

- **Who turns it on:** an administrator turns it on in the same dialog. They choose Anthropic (Claude) or OpenAI,
  the model, and the API key. The key is never shown again after saving.
- **What it sends:** the assistant sees only the source's names, captions and data types, never its data. The server
  reads them itself, with your permissions, so it only works on sources you can open.
- **What it can't do:** it never writes MDX or SQL. Your widget's query runs as you.
- **Limits:** each person can make 30 assistant requests an hour, and every request is logged.

### Insights under charts

Turn on **Show an insight under the chart** in an analysis widget's settings. A caption appears under the chart and
follows the dashboard's filters.
- **For a trend**, it gives the latest change, the change on a year earlier, what drove the change, a turn after a
  run, the peak, and unusual points.
- **For a breakdown**, it gives the leader and the last, with their shares.

For example:

> Sales fell 58.2% in the latest month (Dec: 210,167, against 503,082 in Nov). That is the first fall after 6 rises.

These numbers are computed directly from the chart's data, and the same caption prints in the PDF. If an administrator also turns on
**Let the assistant word insights under charts**, the assistant can word the caption instead. That sends the chart's
computed facts (aggregated values and their labels) to the AI provider, so it is off by default. A worded caption that
contains any number not in the facts is replaced by the standard wording.

## Scheduling and PDFs

The schedule button runs the dashboard on a timetable and saves a PDF. Schedules can set their own filter values,
and each page prints under its title with sections and containers laid out. **Run in background** does the same once.
Scheduled runs appear in the console under **Schedules**.

## What to expect

- Widgets show only data your permissions allow. A widget whose file you can't open shows an error instead.
- Analysis widgets need Studio Analysis installed, and report widgets need Studio Report.
- Screenshots were taken on a Pentaho Server 11.1 test server with the SteelWheels sample data.
