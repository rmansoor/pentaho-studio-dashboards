# Studio Dashboard: user guide

Studio Dashboard is the Helix tool for dashboards. It replaces Dashboard Designer. A dashboard puts charts, tables,
KPI tiles, filters and text on a grid. Filters and clicks drive every widget at once. A dashboard can print to PDF on a
schedule, send alerts when something unusual happens, carry comments on data points, and show inside other web pages.

Analytics Studio has four parts that work together. A dataset published in Data access becomes a **reporting
model**, which Studio Report uses, and a **cube**, which Studio Analysis uses. Studio Dashboard puts saved
analyses and reports side by side, or builds charts and tables of its own on the same data. Each part has its own guide:

| Tool | What it's for | Guide |
| --- | --- | --- |
| Data access | Connections and datasets | `data-access/docs/user-guide.md` |
| Studio Analysis | Charts and pivot tables on a cube (`.xview`) | `pentaho-analytics-studio/docs/user-guide.md` |
| Studio Report | Table reports on a reporting model (`.xtable`) | `pentaho-studio-reporting/docs/user-guide.md` |
| Studio Dashboard | Dashboards built from analyses, reports and data (`.xboard`) | this page |

> The screenshots come from two places. Most were taken on a Helix 11.1 test server with the SteelWheels sample data
> and two made-up demo companies: *Flowboard*, a SaaS business, and *Meridian Health*, a health system. The newer ones
> (filter bar, metrics, alerts, comments, version history, themes and others) were taken in a test page that runs the
> real screens against made-up data. Which buttons you see depends on your permissions. If a button in this guide is
> missing for you, ask your administrator.

**Contents**

1. [Who can do what](#who-can-do-what)
2. [Getting started](#getting-started)
3. [Reading a dashboard](#reading-a-dashboard)
4. [Building a dashboard](#building-a-dashboard)
5. [Filters and parameters](#filters-and-parameters)
6. [Widgets in detail](#widgets-in-detail)
7. [Start from a cube or model](#start-from-a-cube-or-model)
8. [Charts and tables from data](#charts-and-tables-from-data)
9. [The assistant](#the-assistant)
10. [Metrics catalog](#metrics-catalog)
11. [Look and feel](#look-and-feel)
12. [Saving, versions and sharing](#saving-versions-and-sharing)
13. [Scheduling PDFs](#scheduling-pdfs)
14. [Smart alerts](#smart-alerts)
15. [Comments on data points](#comments-on-data-points)
16. [Show a dashboard in another web page](#show-a-dashboard-in-another-web-page)
17. [What to expect](#what-to-expect)
18. [Messages you may see](#messages-you-may-see)
19. [For administrators](#for-administrators)
20. [Troubleshooting and FAQ](#troubleshooting-and-faq)
21. [Quick reference](#quick-reference)

---

## Who can do what

Helix checks two things: the **permissions** your role has on the server (set under **Administration → Permissions**), and
the **sharing** of each file and folder (set in **Files → Share**). Data is always read as you, so cube roles and
row-level security on datasets decide which numbers you see.

| To do this | You need |
| --- | --- |
| Open and read a dashboard | **Read Content** permission, and read access to the `.xboard` file. Each widget also needs read access to the file it shows (an analysis or report), and access to its data. |
| Create or change a dashboard | **Create Content** permission, and write access to the folder you save in (your home folder always works). Publish isn't needed. |
| Schedule a PDF or create an alert | **Schedule Content** permission. A schedule runs as you. |
| Create a metric (a draft) | **Create Content** permission. |
| Certify metrics, or change or delete certified ones | **Administer Security**, or the certifying role an administrator chose. |
| Comment on a data point | Read access to the dashboard, and the data behind the point. |
| Mention people in a comment, or delete others' comments | The right to change the dashboard's sharing, or **Administer Security**. |
| Send an alert to a group | Membership of a role the administrator allowed for group alerts. |
| Brand themes, load-time queries, assistant settings, certified-only data, preview as role, usage report, sites per dashboard, service identities, metrics catalog settings | **Administer Security** (administrators). |

---

## Getting started

### Signing in and the console

1. Open `https://<your-server>/pentaho/Login` and sign in with your Helix user name and password, or with your
   organization's single sign-on if your server uses it.
2. Open the console at `/pentaho/console`.

The left menu has:
- **Home**
- **Files**
- **Schedules**
- **Datasets**
- **Data sources**
- **Administration** (administrators only)

Home shows shortcuts, your **Favorites** (marked with the star) and **Recent** files.

![The console home page](images/console-home.jpg)

### Creating something new

The blue **New** button at the top right creates any type of content:

- **New folder** and **Upload files**
- **Database connection**
- **Analysis**, **Dashboard** and **Report** (the Studio tools)

![The New menu (an older picture: the items now read Analysis, Dashboard and Report)](images/console-new-menu.jpg)

The Studio items also appear in the classic user console under **File → New**.

Opening a Studio tool without a file shows the **Analytics Studio** start page. From there you can begin a new
analysis, report or dashboard.

![The Analytics Studio start page](images/studio-home.jpg)

### Finding things

**Search Helix** (⌘K on a Mac, Ctrl+K on Windows) finds files, datasets, connections and commands by name. Type
a few letters, then press Enter to open the highlighted result.

![Searching for "Flowboard"](images/console-search.jpg)

### Opening existing files

In **Files**, open any `.xview`, `.xtable` or `.xboard` file and it starts in its Studio tool. Each tool opens in
**View** mode for reading. Switch to **Edit** with the toggle at the top right if you can change the file.

A dashboard opened on its own (outside the console) has **Home** and **Open in console** links at the top, which lead
back to the console.

The dashboard pages are in English, German, Spanish, French and Simplified Chinese. They follow the language your
browser or your Helix settings ask for.

---

## Reading a dashboard

![A dashboard in View mode: Flowboard SaaS Metrics](images/dashboard-view.jpg)

The header in View mode has, from left to right:

| Button | What it does |
| --- | --- |
| **New**, **Open…** | Start a new dashboard, or open another file. |
| Calendar (**Schedule…**) | Schedule a PDF of this dashboard (see [Scheduling PDFs](#scheduling-pdfs)). |
| Bookmark | Your saved views (see [Saved views](#saved-views)). |
| **@** (**Mentions**) | People who mentioned you in comments. Shown when comments are on. |
| **Ask this dashboard** | Questions about the numbers (see [Ask this dashboard](#ask-this-dashboard)). Shown when an administrator turned it on. |
| ↻ **Refresh all** | Runs every widget's query again. |
| **⋯ More** | **Version history**, **Copy link to this view (with filters)**, **Kiosk mode (wall screen)**, and **Sites that show your dashboards** when embedding is on. In Edit mode it also has **Metrics catalog** and **Import Dashboard Designer file**. |
| **View / Edit** | Switch between reading and changing the dashboard. |

Administrators also see **Preview as role** and **Usage report** (see [For administrators](#for-administrators)).

Each widget shows when its data was fetched ("as of 05:51 AM"). Its **⋮** menu has:
- **Comments…**: the comments on this widget's points;
- **Open in editor**: opens the saved analysis or report it shows, in a new tab;
- **Refresh**: runs only this widget again;
- **Alert me…**: an alert on this widget (charts and KPI tiles on a cube, on a saved dashboard).

### Filters and click-to-filter

Filter controls narrow every widget that listens to them. Clicking a bar, point or row also opens a menu:
- **Filter the dashboard by …**: sets a filter for the whole dashboard.
- **Drill down to …**
- **Show details**
- **Open … for …**, when the widget links to another dashboard, analysis or report.
- **Comment on this point…**, when comments are on.

![Clicking a bar: filter the dashboard, drill down, or show details](images/dashboard-click-menu.jpg)

After you filter, the **Filtered by** bar at the top lists the active filters. Remove one with ✕, or choose
**Clear all**. A chip set by a click says which widget set it ("· from Sales by territory"); clicking the chip scrolls to
that widget.

![The dashboard filtered by Classic Cars](images/dashboard-click-filter.jpg)

On charts you can also select several points at once:
- Shift-click adds more points.
- The brush tools at the top right of a chart select a range, an area or a lasso.
- A range of periods filters by its dates.

You can select at most a set number of points at a time. Above it, the dashboard says "That selects … points. Select
at most … at a time, or a range of periods."

### Filter controls

A filter control can be:

| Control | How it works |
| --- | --- |
| **Drop-down** | Pick one value, or several when the filter takes **Several values**. **All** clears it. |
| **List**, **Radio buttons**, **Check boxes** | The values in a list. **All** is checked until you pick one. |
| **Button bar** | One button per value. Click again to clear. |
| **Text box** | Type a value and press Enter. |
| **Date**, **Date range** | One day, or a from–to range. Presets: **This month**, **Last 3 months**, **This quarter**, **This year**, **Last year**, **All time**. |
| **Relative period** | **Last** or **Previous** *n* days, weeks, months, quarters or years. It moves with the calendar. |
| **Number range** | A lowest and highest value. |
| **What-if slider** | One number used by calculated measures (see [What-if sliders](#what-if-sliders)). |

Long lists load 500 values at a time. When a list has more than 12 values, or more than one page, a **Search…** box
appears; it searches on the server, so values past the first page are found too. "Showing 500+. Type to narrow." means
there are more.

A filter can be **narrowed by** another one. For example, a Country filter narrowed by Territory only offers the
countries in the chosen territory. Choices that no longer fit are cleared.

### The filter bar

Dashboards made with **Start from a cube or model** put their filters in one compact **filter bar** across the top. Each
filter shows its label beside its box. On a narrow screen the filters wrap onto more lines. On a phone they move into
the **Filters** sheet.

![A filter bar: three filters on one line, labels beside the boxes](images/dashboard-filter-bar.png)

### When filters apply

Most dashboards run their widgets as soon as you change a filter. A heavy dashboard can wait for **Apply** instead.
Then a bar shows "2 filter changes not applied yet", with **Apply** and **Reset**. Clicking a chart, clearing a chip,
choosing a saved view and the period control still apply at once.

### Drill down and details

**Drill down to Country EMEA** replaces the chart with the next level for that member. A breadcrumb
(*All Territory › EMEA*) takes you back up.

![The drill menu on a bar](images/dashboard-drill-menu.jpg)

![After drilling down: countries within EMEA, with the breadcrumb](images/dashboard-drill-down.jpg)

**Show details** opens a side drawer with the rows behind the number, up to the first 500. **Download CSV**
saves them.
- The rows follow every filter you see: several chosen values, left-out values, dates and rankings too.
- If a filter keeps more than 1,000 members, the drawer names it. **Show rows without this filter** shows the rows
  without it; they then include rows that aren't part of the number.
- If the number isn't a sum (an average, for example), the drawer says the rows don't add up to it.
- If the rows add up to something other than what you clicked, the drawer says so. Refresh the dashboard and try
  again.
- On a report row, **Show the rows behind this line** does the same.

![Details: the rows behind a number](images/dashboard-details.jpg)

### Pages, sections and containers

Large dashboards are organized in three ways:
- **Pages** appear as tabs, for example *Overview*, *Details* and *Views*.
- **Section headings** (⌄ *Detail by year*) fold the widgets beneath them, down to the next section.
- **Containers** group widgets in a card, or in tabs of their own (*By line*, *Trend*).

![A folding section on the Details page](images/dashboard-pages-details.jpg)

![A container with its own tabs on the Views page](images/dashboard-pages-views.jpg)

### Time periods and comparisons

When a dashboard has a **period control**, every time-aware widget shows the same period.

The period can be:
- Last 7, 30 or 90 days;
- Month, Quarter or Year to date;
- a **Custom range**.

It can be compared with:
- **vs previous period**;
- **vs same period last year**.

An **As of** date lets you look at the dashboard as it was on an earlier day ("Periods count back from"). The bar
shows the exact dates being compared.

![A dashboard showing Quarter to date vs the same period last year](images/dashboard-period.jpg)

### KPI tiles

A KPI tile shows one number for the latest period with data. Without a time level it shows the total. It can show:
- a comparison: previous period, the same period a year earlier, or a target;
- the change in % and in units;
- a sparkline of the last 12 periods;
- status colours: green, amber or red, from the change.

A tile on an average or a ratio shows the source's own total for it, never an added-up ratio. If the source has none,
it shows a dash.

![KPI tiles beside a chart and a grouped report](images/dashboard-kpi.jpg)

![One KPI tile: sales vs a year earlier](images/dashboard-kpi-tile.jpg)

A **live tile** is a KPI tile fed by a live stream of numbers (for example orders per second), not by a query. It
shows the latest value and a sparkline of the last 120 points. "Waiting for live data…" means nothing has arrived yet.
Live tiles are set up by an administrator.

### What-if sliders

A **what-if** slider changes a number that calculated measures use, for example *Price change % = +5*. Projected
figures update as you drag. The slider's value appears in the **Filtered by** bar like any filter. Clearing it goes
back to its default.

![A what-if slider driving projected sales](images/dashboard-what-if.jpg)

### Insights under charts

An analysis widget can show a one-line **insight** under the chart, worked out from the chart's own data. It
follows the dashboard's filters and prints in the PDF.
- **For a trend**, it gives:
  - the latest change;
  - the change on a year earlier;
  - what drove the change;
  - a turn after a run;
  - the peak;
  - unusual points.
- **For a breakdown**, it gives the leader and the last, with their shares.

> *Sales rose 25.6% in the latest month (May: 484,036, against 385,529 in Apr), up 77.0% on a year earlier. It
> peaked 6 months ago at 1,089,048 (Nov). Nov (1,086,720) stands out above the usual range.*

![A trend with its insight underneath](images/dashboard-insight.jpg)

### Forecasts, targets and events on charts

A chart can show:
- a **forecast** of the next periods, as a dashed line with a 95% band;
- **target and reference lines**, or bands, from a fixed number or from a filter's value;
- **events** marked on the time axis, such as "Price change".

![A forecast, a target line and an event marker](images/dashboard-chart-extras.png)

### Tables with trends and data bars

A table can show a small **Trend** chart of each row across its columns, and **data bars** behind every number.

![A table with data bars and a trend column](images/dashboard-table-trends.png)

### Maps

Charts can be maps:
- a **region map** of any country (states, provinces or regions), shaded by a measure;
- a **point map** with a circle per place, sized by a measure;
- a world map and a US map.

![A region map of Germany and a point map](images/dashboard-maps.png)

### Annotations

A widget can have arrows, highlights and notes drawn over it. They are part of the dashboard and print in the PDF.

### Data freshness

- Each widget shows when its data was fetched ("as of 14:03").
- If the dashboard has a source load time, it shows that too ("as of 14:03 · loaded 06:00").
- If data is older than the dashboard's limit, the badge says **Stale**. Hover over it to see why. "Refreshing won't
  help until the source is loaded again" means the data itself is old, not the fetch.
- **cached** means the answer came from the server's result cache. **Refresh** on the widget runs its query again.

### Saved views

The bookmark button in the header keeps your own named sets of filters for a dashboard.

![The saved views menu, with a view's own menu open](images/dashboard-saved-views.jpg)

- **Save the current filters as a view…** saves the filters you have chosen, and the page you are on, under a name.
- Each view has its own menu:
  - **Show this view** applies its filters;
  - **Open the dashboard with this view** makes it your default, so the dashboard opens with those filters.
    **Stop opening with this view** undoes it;
  - **Copy link** copies the dashboard's address with the view's filters;
  - **Rename…** and **Delete**.
- Views are stored in your own user settings. Other people don't see your views or your default, and each person
  can have a different default on the same dashboard.
- A link that already carries filters (for example one a colleague shared) opens with those filters, not your
  default.

### Sharing a filtered view

**⋯ → Copy link to this view (with filters)** copies a link that reopens the dashboard with your current filters and
page. Your choices are also kept in the address bar, so you can bookmark a filtered view. The person who opens the link
still sees only what their own permissions allow.

### Ask this dashboard

When an administrator turned it on, **Ask this dashboard** opens a side panel where you can ask about the numbers, for
example *"Which territory grew the most last year?"*.

- Answers use the filters you have set, and run their queries as you.
- Each answer lists its **Figures** and **Queries it ran**. **Add as widget** puts a query's result on the dashboard.
- A question may run up to 3 queries of up to 50 rows each. "The question took too many steps." means it needed more.
- Worked-out figures (differences, % changes, shares, highest and lowest) are checked. A sentence whose numbers nothing
  backs is left out. An average or ratio is never added up.
- Questions work on dashboards with analyses on a cube.
- Each person can ask 60 questions an hour.
- The questions and the numbers they use go to the assistant's service (see [The assistant](#the-assistant)).

### On a phone or tablet

On a phone, widgets stack in one column and the filters move into a **Filters** sheet. Choose **Show results** to
apply them (or **Apply 2 changes** on a dashboard that waits for Apply). On a tablet, widgets take half or all of the
width, in reading order.

<p align="center"><img src="images/dashboard-phone.jpg" width="300" alt="A dashboard on a phone">&nbsp;&nbsp;<img src="images/dashboard-phone-filters.jpg" width="300" alt="The Filters sheet on a phone"></p>

### Kiosk mode

**⋯ → Kiosk mode (wall screen)** shows the dashboard on a wall screen: no menus, pages in turn, data refreshed, and the
session kept alive all day.
- **Seconds on each page**: how long each page shows. A one-page dashboard stays on its page.
- **Refresh the data every (minutes)**.
- **Copy kiosk link** or **Open kiosk view**. In the kiosk view, **Full screen** fills the screen and **Leave kiosk
  mode** ends it. A small label shows the page ("Overview · 2 of 3").

### Accessibility

- Every chart has a text description that screen readers read.
- In Edit mode, each widget's grip is a button. Arrow keys move the widget, and Shift with arrow keys resizes it.
- **Theme → Chart colours: Colour-blind safe** switches every chart to colours that people with colour blindness can
  tell apart.

---

## Building a dashboard

Choose **New → Dashboard**, or switch an existing dashboard to **Edit**. An empty dashboard offers **Start from
a cube or model**.

![A dashboard in Edit mode](images/dashboard-edit.jpg)

In Edit mode:
- Drag a widget by its title bar (⋮⋮) and resize it from its corner. With the keyboard, use the grip button and the
  arrow keys.
- Each widget's **⋮** menu has the items in [The widget menu in Edit mode](#the-widget-menu-in-edit-mode).

The edit toolbar, left to right:

| Button | Purpose |
| --- | --- |
| **New**, **Open…**, **Save**, **Save as…** | File |
| **Undo**, **Redo** | History (Ctrl+Z and Ctrl+Shift+Z) |
| **+ Add widget** | Adds a widget (see below) |
| **Layout** | **Desktop**, **Tablet** or **Phone**: which device's layout you are arranging |
| **Data** | **Refresh all**, **Auto refresh**, **Data freshness**, **Add a period control**, **Parameters (labels, defaults, names)** |
| **Theme** | Built-in and brand themes, and chart colours |
| **⋯ More** | **Version history**, **Copy link**, **Kiosk mode**, **Metrics catalog**, **Import Dashboard Designer file** |

![The Data menu](images/dashboard-data-menu.png)

- **Auto refresh** reloads the whole dashboard every 30 s, 1, 5 or 15 minutes, or every hour. **Off** by default.
- **Data freshness → Warn when data is older than** 5, 15 or 60 minutes, 4 hours or 1 day. **Off** by default. **Source
  load time…** sets where the source's load time comes from (see [Source load time](#source-load-time)).

### Add widget

Choose **+ Add widget**:

![The Add widget menu](images/dashboard-add-menu.jpg)

| Item | What it adds |
| --- | --- |
| **Chart or table from data…** | A chart or table built on a cube, dataset or model, kept in the dashboard (see [Charts and tables from data](#charts-and-tables-from-data)). |
| **Drag fields onto the page…** | A **Fields** panel. Drag a field onto the page to start a chart there. |
| **Ask for a widget (describe it in words)…** | The assistant builds a widget from a sentence. |
| **Start from a cube or model (a first dashboard)…** | A whole starter dashboard in one click. |
| **Filter for a level or column of this data…** | A filter, connected to every widget whose data has that level or column. |
| **Analysis (chart or pivot)** | A saved analysis (`.xview`). **Show as** can change its chart type. |
| **Report (table)** | A saved report: a Studio report (`.xtable`), or a Report Designer file (`.prpt`) made in Quick. |
| **KPI tiles** | One measure with a comparison, a sparkline and status colours. |
| **Filter control** | A filter of any kind (see [Filter controls](#filter-controls)). |
| **Text** | Formatted text. `{parameter}` shows a filter's current value. |
| **File or web page** | Another file on this server (such as a Report Designer report), or an allowed web page. |
| **Section heading (folds the widgets below it)** | A heading that folds the widgets below it. It can start folded. |
| **Container (card or tabs holding widgets)** | A card, or a set of tabs, holding its own grid of widgets. |

A `.prpt` shows as a table when it was made in Quick and its data wasn't changed in Designer. Its filters, links and
details then work as for an `.xtable`, and viewers need only read access to the file. Any other `.prpt` shows with a
**File or web page** widget instead. When Quick reports are `.prpt` files on the server, **Save as file…** on a table and the
Dashboard Designer import make `.prpt` files, not `.xtable` files.

### The widget menu in Edit mode

| Item | What it does |
| --- | --- |
| **Settings…** | Title, source, interactions and the widget's own options (see [Widget settings](#widget-settings)). |
| **Edit table…**, **Edit chart…** | Change a chart or table built in the dashboard. |
| **Edit data…** | Change the data a built widget uses. Its filter connections are kept only where they still fit. |
| **Save as file…** | Save a built widget as its own `.xview` or `.xtable` file. The widget then shows that file. |
| **Make a copy here** | Copy a saved analysis or report into the dashboard. The file is unchanged. |
| **Open in editor** | Open the widget's file in Studio Analysis or Studio Report, in a new tab. |
| **Refresh** | Run this widget again. |
| **Duplicate** | A copy of the widget beside it. |
| **Forecast, targets and events…** | Chart extras (analysis widgets). |
| **Trend and data bars…** | Table extras (analysis widgets shown as a table). |
| **Annotations…** | Arrows, highlights and notes over the widget. |
| **Move to *page***, **Move into *container***, **Move out to *page*** | Move it to another page, into a container or out of one. |
| **Remove** | Take it off the dashboard. A removed container puts its widgets back on the page. |

### Widget settings

Choose **⋮ → Settings…** to set:
- the **Title**, and **Show title**. A hidden title shows greyed with a **hidden** badge in Edit mode;
- the **Source file**, with **Browse…**, or for a built widget the **Data** it uses;
- **Show as**, to change the chart type (**As saved** keeps the analysis's own);
- **Show an insight under the chart**, and **Word it with the assistant** when that is on;
- **Interactions**: **Listen to a parameter** for filters this widget obeys, and **On click, set** for the filter
  a click on this widget sets. **Match values by caption or key** decides how values from a cube reach a report column,
  or the other way round;
- **Open a dashboard, analysis or report on click** (see [Linked dashboards](#linked-dashboards));
- the widget's own **Auto refresh**. It re-runs only this widget.

![Widget settings](images/dashboard-widget-settings.jpg)

### Pages

- **Add page** (beside the page tabs) creates a page. The page menu (**Page options**) renames it, moves it left or
  right, or deletes it. Double-click a tab, or press F2, to rename it.
- Deleting a page moves its widgets to the page beside it. A dashboard keeps at least one page.

### Sections and containers

- A **section heading** goes across the page. **Start folded** makes it start closed for viewers.
- A **container** is either **A card (one set of widgets)** or **Tabs**. Type one tab name per line. Renaming keeps
  each tab's widgets; widgets on a removed tab move to the first tab.
- To put a widget in a container, use the widget's menu: **Move into *container*** (or **Move into *container* › *tab***).
  An empty container says so.
- Inside a container, widgets have their own 12-column grid. Drag them by their grip.

### Filter bars

A **filter bar** is a card container that holds only filters set to **Show the label beside the box**. It draws as one
row, 40 pixels high, with no title bars. **Start from a cube or model** makes one for you. To make your own:

1. Add a **Container** and choose **A card (one set of widgets)**. Untick **Show title**.
2. Add your filters, and in each filter's settings tick **Show the label beside the box**.
3. Move each filter into the container with **Move into *container***.
4. Make the container one row high.

In Edit mode the bar has a grip and a menu, and each filter keeps its own menu (**Settings…**, **Move out to *page***).
You can't drag filters to reorder them inside the bar. Move one out and back in to put it last. On a phone, the bar is
left off the page and its filters go into the **Filters** sheet.

![A filter bar in Edit mode](images/dashboard-filter-bar-edit.png)

### Layouts for tablets and phones

Tablet and phone layouts are made automatically from the desktop layout, in reading order. To change one, choose
**Layout → Tablet** or **Phone** and drag or resize there. From then on that device keeps its own layout, until you
choose **Back to automatic**. Widgets added later go below the arranged ones. On a phone, filters go into the
**Filters** sheet.

![Arranging the tablet layout](images/dashboard-tablet.jpg)

### Period control

**Data → Add a period control** puts the period bar at the top. It applies to every time-aware widget. It has:
- the period;
- the comparison;
- the **As of** date;
- **Remove period**.

![The period control in Edit mode](images/dashboard-period-edit.jpg)

### Source load time

**Data → Data freshness → Source load time…** shows when the data source was last loaded, next to each widget's fetch
time. **Read the load time from**:
- **Nowhere: show only the fetch time** (the default);
- **A date column of a report model**: its latest value is used, for example an ETL audit table's load timestamp;
- **A load-time query set up by an administrator**.

**Stale warning measures** decides which time the **Warn when data is older than** setting compares: **When each
widget's data was fetched**, or **When the source was loaded**.

![Data freshness settings](images/dashboard-freshness.jpg)

### Import a Dashboard Designer file

**⋯ → Import Dashboard Designer file** converts a `.xdash` file. Analyzer reports inside it become Studio analyses,
saved next to the new dashboard. When it's done, **What changed in the import** lists what didn't carry over, for
example:
- filters of a kind Studio doesn't have, which are skipped;
- chart types Studio doesn't have, which show as column charts;
- links on members, which aren't carried over;
- parameters no panel used, which are dropped;
- a theme with no Studio equivalent, which is replaced by the light theme.

If the import stops part way, it lists the files it saved before it stopped, so you can delete them.

**From Files.** Opening a `.xdash` file in the console's **Files** shows "No viewer for .xdash files" with
**Import as Helix dashboard** next to **Download** (when Studio Dashboards is installed and you may create dashboards).
Studio Dashboards first checks that the file is a Dashboard Designer file, then asks: "Import *name* as a Helix
dashboard? A copy goes in *folder*/*name* (imported). The original is unchanged." **Import** makes that new folder next
to the file (" 2", " 3"… if the name is taken; your home folder if you can't write next to the file) and opens the new
dashboard for editing. **Cancel** writes nothing.

![Files: a Dashboard Designer file with Import as Helix dashboard](images/import-from-files.png)

---

## Filters and parameters

Filters set **parameters**, and widgets listen to them. You don't need to name them yourself.

### Add a filter for…

**Add widget → Filter for a level or column of this data…** (or **Add a filter for…** in the Parameters dialog)
lists the levels of the cubes and the columns of the models this dashboard's widgets use. Type to search.

![Adding a Territory filter: it will filter both charts and the report](images/dashboard-add-filter-for.png)

Pick one, for example **Markets › Territory**. Studio Dashboard then:
- adds a Territory filter at the top of the page;
- makes every widget whose data has that level listen to it;
- includes report columns with the same name.

You can untick any widget before choosing **Add filter**. Date and number columns get a range control.

If the dashboard already has a filter for it, you can **Use the existing filter**, or **Add a second, separate filter**.
"Add an analysis or a report first: filters come from the data they show." means the dashboard has no data widgets yet.

### The Parameters dialog

**Data → Parameters (labels, defaults, names)** lists the dashboard's parameters.

![The Parameters dialog](images/dashboard-parameters.png)

For each parameter you can:
- see where it's used: the filter that sets it, the widgets it filters, the clicks that set it, the filters it
  narrows, and where its value is shown;
- set its **label**, which the "Filtered by" bar and schedules show;
- set its **default**, the value viewers start with. **Use current value** takes what you have chosen in the
  dashboard now; **Clear (All)** starts on everything. A link that carries filters, and a viewer's own default saved
  view, still come first;
- **rename** it. Names use letters, digits, `-` or `_`, and start with a letter. The new name is used everywhere the
  dashboard names it, including `{name}` in text. Links and saved views that name the old name lose that filter.
  What-if values keep their name, because analyses' formulas use it;
- **remove** it when nothing uses it, or **Remove *n* unused** at once.

You can also add an **Empty parameter**: one with no filter control, set by clicks or used in text.

Changes apply when you choose **Done**, and **Undo** reverses them.

**Filters apply** at the top of the dialog sets when filter changes take effect:
- **As viewers choose them** (the default): each change re-runs the widgets.
- **When viewers press Apply**: changes wait until Apply. This suits heavy dashboards.

### Filter control settings

In a filter's **Settings…**:
- **Sets parameter**: the parameter it sets (**Pick existing**, or **New parameter…**).
- **Control**: the kind of control (see [Filter controls](#filter-controls)).
- **Several values**: whether viewers can pick more than one.
- **Show the label beside the box**: the label goes beside the control, in one row with no card title. Use it for
  filter bars.
- **Values come from**: **A cube level**, **A report model column**, or **A fixed list** (one value per line).
- **Narrowed by**: other filters this one follows. It must come from the same cube (or the same report model), and
  it can't be the same level or column. A fixed list can't be narrowed.
- For a **Number range** or **What-if slider**: **Lowest**, **Highest** and **Step**.

### Values from cubes and from reports

One parameter can feed both cube widgets and report widgets. Cube members reaching a report column, and report values
reaching a cube level, are matched by caption by default; numbers and dates by value. If the column holds the level's
key instead (for example `YEAR_ID`), set **Match values by → key** in the widget's **Interactions**. The Parameters
dialog warns when a parameter gets values from both kinds of source.

### Filters in embedded Helix content

A **File or web page** widget can pass the dashboard's filters to the report or file it shows. In its settings,
**Pass filters to this content** maps each dashboard parameter to one of the content's own parameters. For a
Report Designer report (`.prpt`), the list offers the report's parameters by name.

![Passing Territory and Years to a report's Region and Year parameters](images/dashboard-content-filters.png)

- By default, values are matched to the report's own choices by label (**Match its choices by label**). For example,
  the dashboard's "EMEA" becomes whatever value the report uses for EMEA. You can send the **Caption as shown**, the
  **Member key** or the **Unique name** instead.
- Dates and numbers are sent as plain values. A date range sends its start, and its end too if you name a second
  parameter.
- A filter set to All sends nothing, so the content uses its own default.
- **Hide the content's own prompts** removes the report's prompt panel, since the dashboard's filters drive it.

The content reloads whenever a mapped filter changes.

### Linked dashboards

An analysis or report widget can open another dashboard, a Studio analysis or a Studio report when someone clicks it.
For example, clicking a territory on a summary can open a territory detail dashboard filtered to that territory. In
the widget's settings, under **Open a dashboard, analysis or report on click**, choose:
- the dashboard, analysis (`.xview`) or report (`.xtable`) to open;
- which of its parameters the clicked value sets: for an analysis, one of its prompts (filters marked **Ask viewers**);
  for a report, one of its prompts;
- where it opens: **This tab, with a link back** ("← Back to …" returns to this dashboard with its filters), **A new
  tab**, or **A side panel** beside this dashboard;
- **Also pass this dashboard's** filters, for example the year. Each sets the target's prompt named like it.

Clicking a member, a point or a report row then offers **Open *file* for *value***.

![A territory detail dashboard opened in a side panel from the summary](images/dashboard-linked-panel.png)

---

## Widgets in detail

### Analysis widgets

An analysis widget shows a saved analysis (`.xview`) or one built in the dashboard. It runs as you each time, with the
dashboard's filters added.
- A chart shows at most a set number of points. "Showing the first … points; filter it to see the rest." means it was
  cut.
- **Show as** in its settings changes the chart type without changing the file.
- Chart types: table, column, stacked and 100% column, bar, stacked and 100% bar, line, area, stacked area, combo,
  pie, donut, scatter, bubble, heat map, tree map, sunburst, funnel, gauge, waterfall, radar, box plot, and maps (world,
  US, region and point).

### Report widgets

A report widget shows a table, 100 rows at a time ("Rows 1–100 of 1,234"). When the source has more rows than the table fetched, it says so. **‹ Previous** and **Next ›** move between
pages. **Download these rows as Excel, with their number formats** saves the rows.

### KPI tile settings

| Setting | What it does |
| --- | --- |
| **Measure**, **Label** | The number to show, and its name. |
| **Latest period of** | The time level. The tile shows its latest period with data. **No time level (total)** shows the total. |
| **Compare with** | **Nothing**, **Previous period**, **Same period a year earlier** or **A target**. A year-ago comparison needs a year, quarter, month or day level. |
| **Sparkline (last 12 periods)** | A small trend line. |
| **Higher is better** | Untick it for costs, where a fall is good. |
| **Green at change of at least (%)**, **Amber at change of at least (%)** | Status colours. Below amber it is red. Leave green empty for no colours. |

### Text widgets

Text supports `# headings`, `**bold**`, `*italic*`, `- lists`, and `{parameter}` values, which show the filter's current
value (or "All").

### File or web page

- **Repository content (any file)**: a report or other file on this server, shown inside the dashboard.
- **…or web address**: a web page. External pages are shown in a sandbox. They can run scripts but can't reach the
  dashboard or your session. The site must allow being shown in a frame.
- Only `http` and `https` addresses work. Addresses with a user name or password are refused. Plain `http` sites, and
  sites not on the server's list when it has one, are refused until an administrator lists them.

---

## Start from a cube or model

**Add widget → Start from a cube or model…** builds a first dashboard for you.
1. Choose a cube or reporting model in **From**.
2. Choose **Create dashboard**. It shows what it is doing ("Looking at its levels…", "Looking at its values (2 of 5)…").

![Starting a dashboard from the SaaS Revenue cube](images/dashboard-starter.jpg)

**From a cube**, you get:
- a **filter bar** across the top, with up to three filters for small levels: years first, then the first small
  dimensions;
- KPI tiles compared with a year earlier, with sparklines;
- a monthly trend;
- a breakdown by the main dimension;
- a top 10.

**From a reporting model**, you get:
- a filter bar with up to three filters for short lists;
- totals by the main text columns;
- a top 10;
- the latest rows.

Every widget listens to every filter. The analyses and reports are kept in the dashboard. If the dashboard already has
widgets, the starter goes on a new page named after the source. Save the dashboard to keep it.

"This cube has no measures to show." or "This model has no columns to show." means the source has nothing the starter
can use.

---

## Charts and tables from data

You can build a chart or table directly in the dashboard, without saving an analysis or report first.

1. Choose **Add widget → Chart or table from data…**.
2. Pick the data: a cube (for charts and pivots), or a dataset or reporting model (for tables and charts). **Used on
   this dashboard** lists the data already in use. Certified datasets have a **Certified** badge.
3. Build the chart or table, choose **Run** to preview it, then **Add**.

![Choosing data for a chart or table](images/dashboard-data-picker.png)

You can also choose **Add widget → Drag fields onto the page…** and drag a measure or field straight onto the grid.

### Tables on datasets and models

- **Columns**: click a field to add it. Each column has a caption, an **Aggregation** (**Each row**, Sum, Average,
  Count, Count distinct, Minimum or Maximum), a **Sort** and a **Total**.
- **Group by**: up to 5 columns, with their order.
- **Filters**: up to 30, with operators such as **equals**, **is one of**, **between**, **contains**, **is empty**.
- **Rows → Show at most** *n* rows (the server shows up to 5,000), **Only distinct rows** and **Grand total line**.
- **Formats…** per number column: **Number**, **Currency** or **Percent**, **Decimals**, **Scale** (thousands, millions,
  billions) and **Symbol**. Rules: highlight when a value is above, below or between numbers, or in the top or bottom
  *n* (or *n*%); a **Colour scale** (red → green, green → red, white → blue); **Data bars**; and arrows.
- **Small chart in totals**: a line or bars in the total row.
- The preview shows the first 500 rows and says "run as you". A table has at most 50 columns.

### Charts on cubes

Drag a measure and a level onto the layout. **Look** sets the **Chart type**, **Colours** (Studio, Ocean, Warm or Mono),
**Legend** (Top, Right, Bottom or None) and **Show values on the chart**. Sorting is on the axis menu. A chart is cut at
1,000 points and a pivot at 5,000 cells; the preview says so. **Suggested** chart types appear for the fields you chose.

### Charts on datasets and models

Choose the **X axis**, the **Y axis (measures)** with their aggregation, and **Colour by**. Add filters in the table
view; they carry over.

### Connecting built widgets to filters

A built widget doesn't follow the dashboard's filters until you connect it. Use the widget's **Settings… →
Interactions**, or **Add a filter for…**, which connects it for you.

### Keep it in the dashboard, or save it as a file

A built widget is kept inside the dashboard file. **Save as file…** saves it as its own analysis or report, so other
dashboards can use it. **Make a copy here** does the opposite for a saved file. Some reports can't be copied in: those
that run their own SQL or OLAP query, have calculated columns, or are crosstabs. The message says which.

---

## The assistant

The assistant uses an AI service that an administrator sets up. It is off until then. It does three things, each turned
on separately:

### Ask for a widget

**Add widget → Ask for a widget…** builds a widget from a sentence, such as *"Sales by territory for the last 4
quarters as a stacked column"*.
1. Pick the cube or reporting model in **From**.
2. Describe the widget.
3. Choose **Build widget**.

The result is a normal widget, opened with its settings so you can check it. "Its query returned no data for now."
means the widget was built but has nothing to show yet.

### Worded insights

When **Let the assistant word insights under charts** is on, an insight can be **Worded by the assistant from computed
facts**. A worded caption that contains any number not in the computed facts is replaced by the standard wording.

### Ask this dashboard

See [Ask this dashboard](#ask-this-dashboard).

### What the assistant sees

- **Ask for a widget** sends only the source's names, captions and data types, never its data. The server reads them
  with your permissions, so the assistant only works on sources you can open.
- **Worded insights** send the chart's computed facts: aggregated values such as totals, changes and shares, with their
  labels.
- **Ask this dashboard** sends the question and the results of the queries it ran (aggregated values with their labels).
- The assistant never writes MDX or SQL that runs as is. Every query runs as you.
- Each person can make 30 widget requests an hour and ask 60 questions an hour. Every request is logged.

### Turning it on (administrators)

Until an administrator turns it on, administrators see **Assistant settings** in the dialog and other people see that it
is off. The administrator chooses:
- **Let users ask for widgets**;
- **Let the assistant word insights under charts** (off by default);
- **Let viewers ask dashboards questions** (off by default).

The AI provider, its model and its key are shared by all assistants (Datasets, Studio Pipelines and Studio
Dashboards). An administrator sets them in the Console, under **Administration › AI providers**. The settings show the
provider and model in use, never a key, with a link to that page. Until a provider is set up there, the assistant stays
off, even when it is turned on here.

---

## Metrics catalog

The **Metrics catalog** holds shared measures, so every dashboard computes "Average price" or "Gross margin" the same
way. A metric is either a **draft** or **Certified**. Widgets keep only a link to the metric, so a change to its
definition reaches every widget that uses it at once. Values always come from your own data permissions.

Open it from **⋯ → Metrics catalog** in Edit mode.

![The Metrics catalog with a certified metric](images/dashboard-metrics-catalog.png)

### Make a metric

1. Choose **New metric**.
2. Choose **Metric on**: **A cube** or **A report model**.
3. **On a cube**: pick the **Cube**, give it a **Name**, and write the **Formula (MDX)**, one MDX expression, for example
   `[Measures].[Sales] / [Measures].[Quantity]`. Choose a **Number format** (Default, Number, Currency or Percent),
   **Decimals**, a **Currency symbol**, and a **Description**.
4. **On a report model**: see [Metrics on report models](#metrics-on-report-models).
5. Choose **Save**. The formula is tried on the cube as you. If the check runs out of time, the metric is saved with
   "The formula check ran out of time, so the formula wasn't verified."

A new metric is a draft, owned by you. Widgets that use a draft show a **Draft metric** badge.

### Use a metric

In a chart's measures, **Metrics** lists the metrics on that cube or model. **Add *name*** puts one in the chart. A
certified metric shows a **Certified** badge with who certified it and when.

### Certify a metric

Certifiers (administrators, and the **Certifying role** an administrator chose) see **Certify** and **Remove
certification** on each metric. A **Certification note** is added to the next metric you certify. Certifying,
removing a certification, changing a certified metric and deleting one are written to the audit log.

| Who | Can |
| --- | --- |
| Anyone with Create Content | Make drafts, change and delete their own drafts. |
| Certifiers | Certify and uncertify, change and delete any metric. |

Deleting a metric asks first: "Widgets that use it will stop showing it." Such widgets then say "A metric this widget
uses isn't available."

### Where a metric is used

Each metric has **Where it's used**. Open it to see the dashboards that use the metric, either in a widget built on the
dashboard or in a saved analysis a widget shows. Each one is a link that opens the dashboard. Saved analyses that use
the metric are listed after them.
- Only files you can open are listed and counted. Certifiers and administrators also see "…and 4 more you can't open",
  but never which ones.
- The list comes from an index the server builds in the background and refreshes every few minutes, so a dashboard
  saved in the last few minutes may be missing. The list says when the index was made ("As of 10:57 AM").
- "The count may be low: the last scan stopped at its limit." means the server has more files than one scan covers.

![Where a metric is used](images/dashboard-metric-usage.png)

### Metrics on report models

A metric can also be on a report model. Choose **A report model**, pick the **Report model**, and give it **Inputs**:
each input is a column of the model and how it's added up (sum, average, count, distinct count, minimum or maximum),
with a short name. Up to 10 inputs.

The **Formula** uses the inputs by name in square brackets, for example `([revenue] - [cost]) / [revenue]`. It's worked
out on each row of a chart after the inputs are added up, so a margin by region divides each region's totals. Formulas
may use arithmetic and logical, maths and information functions (IF, AND, OR, ABS, MIN, MAX, SUM and so on); functions
that reach files, other queries or the environment aren't allowed.

When you save, the inputs are queried and the formula is tried as you, so every input must be a column you can see. In
a model chart, **Metrics** under the measures lists the model's metrics; the chart shows the metric's value only. Its
inputs are read as the person viewing the chart (or the schedule's owner) and never sent to the browser, so someone who
can't see one of the input columns gets an error instead of a value. Charts can't be sorted by a metric yet, and
**Chart → Table** leaves metrics out.

### Limits

- Names up to 80 characters, descriptions up to 1,000, certification notes up to 500.
- Up to 500 metrics on the server, and 50 drafts per person.
- Each person can create or change metrics 20 times a day.

---

## Look and feel

### Themes

**Theme** in the edit toolbar sets the dashboard's look:
- **Light**, **Dark**, **Slate** or **Ocean**;
- any **Brand themes** your administrator made;
- **Chart colours: Each chart's own**, or **Chart colours: Colour-blind safe** for every chart.

![The Theme menu with a brand theme](images/dashboard-brand-themes.png)

A brand theme sets the colours, the font and a logo. The logo shows above the pages, and in the PDF. The PDF uses the
theme's accent, heading font and logo, and charts use the theme's chart colours.

### The Company theme

When an administrator has published the server's brand (Administration → Branding), **Theme** also lists it by its
name, for example **Acme Analytics** with "Company brand" under it. It takes the brand's colours, chart colours, font
(when it is one of the dashboard fonts) and logo. The dashboard stores only the choice: when the brand changes, every
dashboard on the Company theme changes with it. Without a published brand, a dashboard on the Company theme shows as
**Light**. The PDF uses the brand's accent, heading font, logo and chart colours too.

### Brand themes (administrators)

**Theme → Brand themes…** opens the brand theme editor:
- **Name**, **Font**, **Dark background**;
- **Logo**: PNG or JPEG, at most 150 KB;
- **Colours**: accent, accent pressed, accent soft background, page background, card background, text, secondary
  text and lines. **Use default** clears one. A warning shows when white text on the accent is hard to read (contrast
  below 4.5:1);
- a **Sample** that shows the result.

Up to 20 brand themes. **Save themes** saves them for every dashboard to choose.

### Annotations

**⋮ → Annotations…** in Edit mode adds an **Arrow**, a **Highlight** or a **Note** over the widget. Each has its text,
colour and place (from left and from top, in %), and a highlight its width and height. A note can point at something.

![Adding annotations to a chart](images/dashboard-annotations.png)

### Forecast, targets and events

**⋮ → Forecast, targets and events…** on an analysis widget:
- **Forecast**: **Periods to forecast** (0 = none) and **Periods in a season** (for example 12 for months in a year).
  It uses exponential smoothing with a 95% band. A season is used once the chart shows two full seasons.
- **Targets and reference lines**: **Add a line**, with a **Label**, a **Value from** (a fixed number or a parameter), an
  optional **Up to** value for a band, and a **Colour**.
- **Events (every chart on the dashboard)**: **Add an event** with its **Period**, written as the chart's axis shows it
  (for example 2026-03 or Q2 2026), and **What happened**. **Show the events on this chart** turns them on per chart.

### Trend and data bars

**⋮ → Trend and data bars…** on an analysis shown as a table: a **Trend column** (**None**, **Line** or **Bars**) and
**Data bars** (red, green or blue). They show when the widget shows a table, and in the PDF.

---

## Saving, versions and sharing

### Saving

**Save** (Ctrl+S) saves the dashboard. The first save asks for a folder and a name. The Save dialog has a breadcrumb and
a folder tree, and asks before it replaces a file. "You can't save files in that folder." means you can't write there;
choose another, such as your home folder.

A dashboard with unsaved changes shows a dot beside its title. Alerts and some menus wait until it is saved.

### Version history

**⋯ → Version history** lists the saved versions, newest first, with who saved each.

![Version history with a change list](images/dashboard-version-history.png)

- Pick a version to see **Changes in this version**: titles, pages, widgets added, moved, resized or changed, and
  parameters.
- **Preview** opens that version read-only. A banner says so, with **Back to the current version** and **Restore this
  version**.
- **Restore this version** saves it as a new version. The current one stays in the history.
- If the server keeps only the latest save (repository versioning is off), the dialog says there is no history.

![Previewing an older version](images/dashboard-version-preview.png)

### Sharing

Share a dashboard like any other file, in **Files → Share**. People who can read the dashboard still need read access
to each widget's file and data. A widget they can't open says what can't be opened and who can help, instead of
showing data.

---

## Scheduling PDFs

Choose the calendar icon (**Schedule…**) in the header.

![Scheduling a dashboard: the period is set for this schedule](images/dashboard-schedule.jpg)

1. Set the **Schedule name**.
2. Set **Repeat**: Once, Daily, Weekly (pick the days) or Monthly. Then set the starting date and the time.
3. Choose **Save output to folder** and the **Format**: PDF.
4. Under **Values for this schedule**, set filter and period values for this schedule only. **Reset to saved** goes
   back to the file's own values.
5. Tick **Also email the result** to send it to a list of addresses. Email uses the server's email settings.
6. Choose **Create schedule**.

The schedule runs the saved version of the file, so save first. Manage all schedules in the console under
**Schedules**.

### What the PDF shows

- Each page prints under its title, with sections and containers laid out. Filters and filter bars don't print.
- The footer says when the data was fetched and, if set, when the source was loaded.
- Charts are drawn on the server as the screen draws them, as vectors. A chart too big or slow to draw prints as its
  table.
- An analysis shown as a table prints as on screen, with its subtotals, total columns, formats and colours. Only its
  first 25 rows print.
- A table built in the dashboard prints as it looks on screen: each column's number and date format, its own style,
  its conditional formatting (colour rules, colour scales, data bars and trend icons), and its total rows with their
  small charts. Numbers and dates are written as US English writes them, since a PDF has no reader's language. Groups
  print as leading columns, and the PDF shows the first rows of a long table.
- Forecasts, reference lines, events, trend columns, data bars and annotations print.
- A KPI tile's period names its year ("May 2005").
- Comments don't print.

### How queries run in a PDF

A chart or KPI tile you built in the dashboard on a cube is rebuilt on the server for every PDF, from its settings and
the cube as the schedule's owner sees it. What you saved with the dashboard doesn't decide the query. If a chart can't
run, for example because it uses a level the owner can't see, or a calculated measure whose formula isn't a single
expression (no comments, semicolons, commas outside brackets, or `LookupCube`), the PDF says why in the chart's place.
A relative date filter with no fixed date counts back from the day the PDF is made, in the schedule's time zone, or the
server's if it has none. This also applies to saved analyses on the dashboard, and the PDF names the periods they cover.

If the PDF says that a widget's rows may not match the screen, save its analysis again, and then the dashboard. The
email says so too, and your **Schedules** page shows a note until a run without the problem.

Background runs count toward their owner's limit of runs at once on the server.

---

## Smart alerts

An alert watches one widget and emails you only when something changes. You don't set thresholds for unusual values:
the alert learns what is normal from the widget's own history.

Alerts work on analysis charts and KPI tiles on a cube, on a saved dashboard in View mode. Choose **⋮ → Alert me…** on
the widget. A widget you have an alert on shows a bell.

![Creating an alert for a group](images/dashboard-alert-group.png)

### Settings

| Setting | What it does |
| --- | --- |
| **Alert me when** | **Something is unusual**, or (KPI tiles) **The value crosses a number**. |
| **Sensitivity** | **Low: only big surprises**, **Medium**, or **High: smaller changes too**. |
| **Direction** | **Rises or drops**, **Rises only** or **Drops only**. |
| **Leave out the period still under way** | Ticked by default, so a half-finished month doesn't look like a drop. |
| **When the value is** | For a crossing: **below**, **at or below**, **above** or **at or above** a **Number**. |
| **Check** | **Every day** or **Every week** (pick the **Day**), **At** a time. |
| **Send to** | Your own address. Your sign-in address is used unless you enter another. |
| **Who gets it** | **Me only**, or **Everyone in *group*** (see [Alerts for a group](#alerts-for-a-group)). |

**Test now** runs the alert at once and shows what it would send, for example "One unusual value in 'Sales by
territory'…", or "Nothing unusual now in 4 series." **Create alert** saves it as your own schedule of the dashboard.

### How "unusual" is decided

- The alert runs the widget's own query again, as you, over its time level, with no dashboard period. Each member of the
  chart's other level is its own series.
- It compares the latest period with the same period in earlier years when there are at least 3 earlier seasons, else
  with the recent periods.
- A series needs at least 8 earlier periods before it can be judged.
- The sensitivity sets how far from normal a value must be.
- A run sends nothing when nothing is unusual.

### What the alert sends

- Only values you can see: the query runs as you, with your cube roles and row security.
- Only to your own address, through the server's email settings.
- Without an address, the results go to your output folder ("With no email address set, its results go to …").

### Managing alerts

Alerts are schedules. Change or delete them in the console under **Schedules**. Each person can have 20 alerts. More
don't run: "You have 20 alerts, the most one person can have. Delete one first."

### Alerts for a group

An alert can go to a group (a role) instead of only you: in **Alert me…**, pick the group under **Who gets it**.
You can only pick groups you are a member of, and only groups an administrator has allowed (none are allowed until an
administrator lists them).

- Every member gets their own alert, worked out as them: only the values their own permissions and row security let
  them see, sent to their own address.
- Members who can't open the dashboard get nothing.
- You never see other members' values. The schedule's log shows only how many members were sent an alert, had nothing
  new, couldn't open the dashboard, had no address or stopped the alerts.
- **Test now** shows what you would get.

The email says who set up the alert and for which group, and has a link to stop it. The link opens the dashboard with a
banner and a **Stop these alerts** button (**Start them again** undoes it).

![The banner a group member sees, with Stop these alerts](images/dashboard-alert-stop-banner.png)

Limits: groups of more than 50 members don't run, each person may have 3 group alerts, and each member's check counts
toward your alerts' hourly limit and a limit for the whole server.

---

## Comments on data points

You can comment on a bar, a point or a cell. Choose **Comment on this point…** in the click menu, or **⋮ →
Comments…** on the widget. A widget with comments shows chips under it ("2026-03: 2 comments"); click one to open the
thread.

![Comments on a point, with a reply](images/dashboard-comments.png)

- **What a comment is pinned to.** The widget, the measure, the members (or column values) and the period, not the
  filters. It stays on its point when you change an unrelated filter. **Your value now** shows the point's value as you
  see it now. "Not in what you see now" means the point isn't in your current view. You can also comment **On the whole
  widget**.
- **Replies** are one level deep.
- **Who sees a comment.** Only people who can open the dashboard, and only if they can see the commented point
  themselves: before a comment is shown, its point is checked as the viewer. Someone whose role hides that point gets
  nothing about it, not even a count.
- **Your words are shared as you wrote them.** A comment is plain text in the author's own words. No measured value is
  stored with it, but if you type a number into the comment, everyone who can see that point reads it.
- **@mentions.** Type `@` to mention someone. People who can change the dashboard's sharing, and administrators, can
  mention others; the list only offers people who can open the dashboard. For everyone else the `@` stays plain text.
  A mention shows in the mentioned person's **Mentions** (the @ button in the header) and, if the server's email is set
  up, sends an email that says only who mentioned them, on which dashboard, with a link. The address comes from the
  email the user set in their own settings.
- **Deleting.** You can delete your own comments; people who can change the dashboard's sharing and administrators
  can delete any. The text is removed for everyone. Every delete is recorded in the audit log.
- **Limits.** Comments are at most 2,000 characters; each person can add 50 a day and mention up to 10 people in one;
  mention emails stop after 20 a day per person (the in-app list still shows them); a dashboard holds up to 1,000.
- Comments aren't printed in PDFs. They follow the dashboard when it is renamed or moved, and are removed when it is
  deleted for good (a dashboard in the trash keeps them).

---

## Show a dashboard in another web page

A portal or intranet page can show a dashboard, set its filters, and hear when a viewer filters or clicks it. There are
three ways, from simplest to most involved:

| Way | The viewer | Use it for |
| --- | --- | --- |
| Same site | Signs in to Helix as themselves | An intranet beside the Helix server |
| Another domain, viewer allows it | Signs in once in a small window and clicks **Allow** | A portal on another domain |
| Another domain, service identity | Doesn't sign in | A public or partner site where every visitor may see the same thing |
| Another domain, a named person's grant | Doesn't sign in; sees what one person sees, after that person approves | A partner portal that should show one person's own view |

### Same site

**An administrator allows the web site first.** They list the site's exact origin in `embed-host-origins` (see [For
administrators](#for-administrators)). Until a site is listed, a dashboard can't be shown in its pages.

**Sign-in.** The dashboard uses the viewer's Helix session, so the page must be on the same site as the server, for
example `portal.example.com` beside `helix.example.com`, and the viewer must be signed in.

**In the page:**

```html
<script src="https://helix.example.com/pentaho/content/studio-dashboards/resources/web/sdk/studio-dashboard.js"></script>
<studio-dashboard id="sales" server="https://helix.example.com/pentaho"
                  path="/public/Sales/Overview.xboard"
                  parameters='{"territory":["[Markets].[EMEA]"]}'></studio-dashboard>
<script>
  const d = document.getElementById('sales');
  d.addEventListener('ready', (e) => console.log('filters', e.detail.parameters));
  d.addEventListener('parameterschange', (e) => console.log('filters now', e.detail.parameters));
  d.addEventListener('widgetclick', (e) => console.log(e.detail.widget, e.detail.parameter, e.detail.values));
  // later: d.setParameters({ territory: ['[Markets].[APAC]'] }); d.refresh();
</script>
```

- **Filters** are named by the dashboard's parameter names. Values are written as in a dashboard's address: a
  member's unique name such as `[Markets].[EMEA]`, a date `d:2004-01-01`, a number `n:5`. An empty list means All.
  Values that aren't well formed are ignored, as in a shared link.
- **Height.** The frame follows the dashboard's height unless you give a `height` attribute.
- **What it shows.** The dashboard opens in view mode, with the viewer's own permissions. Nothing more is shared
  with the page than the filter values and clicks above.
- **Try it out.** `docs/embed-example.html` is a small page that does all of this; serve it from
  `http://localhost:5500` and list that origin while you try it.

### A site on another domain

A page on another domain (`portal.example.net` showing a dashboard of `helix.example.com`) can't use the viewer's
Helix session. It shows the dashboard with a short-lived token instead, after the viewer allows it.

**An administrator turns it on** by listing the site and setting `embed-token-minutes` (see [For
administrators](#for-administrators)).

**In the page:** copy `sdk/studio-dashboard.js` to the site itself (the page can't load it from the server without a
session) and add `mode="token"`:

```html
<script src="/js/studio-dashboard.js"></script>
<studio-dashboard id="sales" mode="token" server="https://helix.example.com/pentaho"
                  path="/public/Sales/Overview.xboard" height="700px"></studio-dashboard>
<script>
  const d = document.getElementById('sales');
  d.addEventListener('ready', () => console.log('shown'));
  d.addEventListener('embedend', () => console.log('ended: the button is back'));
  d.addEventListener('embeddenied', () => console.log('the viewer said no'));
</script>
```

- **What the viewer sees.** A *Show the dashboard* button (`button-label` changes its text). Its click opens a small
  window of the server, where the viewer signs in if needed, sees which dashboard and which site, and clicks
  **Allow**. The page then shows the dashboard.
- **What it shows.** The dashboard's pages, charts, tables and text, as the server works them out for that viewer.
  The viewer can change the filters (lists, dates and numbers; free-text filters keep their saved value), drill down
  up to 4 levels, and **Refresh**. Exports, saving, comments and **Show details** aren't available in this view.
- **What the site gets.** Nothing but what the viewer sees. It can't change anything or open anything else, and it
  sees only what the viewer can see. The server checks on every request that the site is still allowed, the viewer
  still exists and can still open the dashboard, and the dashboard is still the same file.
- **How long.** The token is renewed while the page is open, up to the administrator's limit (8 hours by default).
  Then the viewer is asked again.
- **Busy servers.** Each embedding has limits on requests per minute. Over them, the view says "Too many requests.
  Try again shortly." Right after the dashboard is saved again, it may say "The dashboard was just updated. Try again in
  a minute."
- **Stopping it.** In any dashboard, **⋯ → Sites that show your dashboards** lists the allowed sites and **Stop all of
  them now** stops every site showing one of yours within a minute; each must ask again. An administrator takes a site
  off the server's list to stop it for everyone.

### A service identity (no sign-in)

An administrator can let a site's own server show chosen dashboards without anyone signing in. The site's server uses
an **API key** to ask for a token, and every visitor sees exactly what one **service identity** user sees.

- The service identity is a Helix user with the **Service Identity** role, and without Administer Security or Publish.
  It can never sign in.
- The administrator lists the dashboards, the sites, the session length, how long the grant lasts, and (recommended)
  the addresses the site's server calls from.
- The key is shown once. It goes in the site's server, never in a web page.
- Share only what may be public to that site's visitors.

See [Embed grants](#embed-grants-api-keys) for the administrator's side.

### A grant for a named person (no sign-in)

Like a service identity, but the site's visitors see what **one named person** sees, with that person's data access.
An administrator can only **ask**: nothing is shown until the person approves the grant themselves.

**When you are asked.** Open any dashboard and choose **⋯ → Sites that show your dashboards**. **Requests to show your
dashboards as you** shows one card per request:
- who asked, and when;
- each site in full, with its host in bold. A host with letters outside plain ASCII also shows its `xn--` form, so a
  look-alike name can't pass as another;
- the dashboards (each opens in a new tab, so you can see what would be shown);
- what approving means: these sites show these dashboards with your data access, to anyone the site shows them to,
  until the end date. The dashboards can change, but they only ever show data you can see yourself;
- the session length, the end date and the addresses the site's server calls from.

If the server can send mail and knows your address, you also get a mail when you are asked, and when you approve. A
mail can't approve anything: it only tells you where to look.

**Approve** asks for your password again. Five wrong passwords block approving for 15 minutes. If you sign in through
your organization's identity provider instead, you approve within 5 minutes of signing in there: when it's longer,
**Sign in again** takes you to the identity provider and back.

**Decline** turns a request down. **End** stops an approved grant at once: the site's keys stop working on their next
request. **Stop all of them now** also ends every grant of yours. Ending can't be undone; the administrator must ask
again. Ten days before a grant ends, its card reminds you.

A request that nobody answers lapses after 14 days. If an administrator widens an approved grant (another dashboard,
site or address, longer sessions, or a later end), it waits for your approval again and its keys stop. Narrowing it
keeps your approval.

---

## What to expect

- **You see only what you may see.** Every widget queries as you, under your server permissions and each
  dataset's row-level security. Schedules and alerts run as their owner (or each group member).
- **Widgets you can't open.** A widget whose file or data you can't open says what can't be opened and who can help,
  instead of showing data.
- **Plugins needed.** Analysis widgets need Studio Analysis installed, and report widgets need Studio Report.
- **Results may come from the cache.** Opening a dashboard again within a few minutes can answer at once from the
  server's result cache ("cached"). Refresh a widget to run its query again. Results are kept per user, so the cache
  never shows you someone else's numbers.
- **Data loads can refresh the dashboard.** A dashboard set up to listen for data-load events (see [For
  administrators](#for-administrators)) also runs its widgets again when the cube's cache is cleared, a model changes,
  or a widget's file is saved again. Other dashboards refresh on their timers or when you press **Refresh**.
- **Buttons depend on your role.** See [Who can do what](#who-can-do-what).
- **Old content.** Dashboard Designer dashboards can be imported (**Import Dashboard Designer file**).
- **Newer files.** "This dashboard was saved by a newer version of Studio Dashboards" means the server's plugin is older
  than the file. Ask your administrator to update it.

---

## Messages you may see

| Message | What it means | What to do |
| --- | --- | --- |
| Your Helix session has expired. Please log in again. | You were signed out. | Sign in again. |
| You don't have access to this data. | Your role can't read the source. | Ask the source's owner or your administrator. |
| The query was cancelled | You changed a filter or left the page while it ran. | Nothing; the new query runs. |
| Query failed (500) | The server couldn't run the widget's query. | Refresh the widget. If it keeps failing, open it in its editor to see the error. |
| The server sent no answer for this query. | The query ended without a result. | Refresh the widget. |
| Choose a saved analysis in this widget's settings. | The widget has no file yet. | Edit → **Settings…** → **Source file**. |
| Configure this filter in its settings. | The filter has no parameter or values yet. | Edit → **Settings…**. |
| Showing the first … points; filter it to see the rest. | The chart was cut to keep it fast. | Filter it, or use fewer levels. |
| That selects … points. Select at most … at a time, or a range of periods. | Too many points selected at once. | Select fewer, or a range. |
| The filters leave no rows behind this number. | **Show details** found no rows. | Clear a filter. |
| These rows make …, not the … you clicked | The rows don't add up to the number. | Refresh the dashboard and try again. |
| A metric this widget uses isn't available. | The metric was deleted, or is on a source you can't read. | Ask a certifier, or pick another measure. |
| Stale · … | The data is older than the dashboard's limit. | Refresh the widget, or wait for the next data load. |
| … isn't on this server's list of sites that dashboards may embed. | A web page widget points to a site that isn't allowed. | Ask an administrator to list it. |
| Plain http sites can't be embedded unless an administrator lists them. | The web page is `http`. | Use an `https` address. |
| This report was made or changed in Designer, so it can't show as a table here. | A `.prpt` that isn't a Quick report. | Show it with a **File or web page** widget. |
| This report runs its own SQL or OLAP query, so it can't be copied into the dashboard. | **Make a copy here** can't copy it. | Keep the widget on the file. |
| The password isn't right. | Approving an embed grant checks your password again. | Type it again. After five wrong tries, wait 15 minutes. |
| This request changed after you opened it. Look at it again before you approve it. | An administrator changed the grant while you had it open. | Close and open **Sites that show your dashboards** again, and read it before you approve. |
| To approve, sign in again at your identity provider. | Your single sign-on sign-in is more than 5 minutes old. | Choose **Sign in again**, then approve within 5 minutes. |
| Approving needs a fresh sign-in, which this server can't do yet for single sign-on accounts. | The server's helix-sso version can't ask for a fresh sign-in. | Ask your administrator. You can still decline or end grants. |
| You can't open every dashboard in this request any more, so it can't be approved. | A dashboard in the request isn't shared with you now. | Decline it, or ask your administrator to change it. |
| A grant for a person needs the addresses the site's server calls from | An administrator's request without caller addresses. | Add the site server's address or block. |
| You can't save files in that folder. | No write access there. | Save in your home folder or another folder you can write to. |
| There's already a file named … there. | The name is taken. | Choose another name. |
| Save the dashboard first. | Alerts need a saved dashboard. | Save, then try again. |
| You have 20 alerts, the most one person can have. | You reached the alert limit. | Delete an alert in **Schedules**. |
| The widget assistant is turned off. | The assistant isn't set up. | Ask an administrator. |
| The widget couldn't be built: … | The assistant's answer didn't make a working widget. | Rephrase, or name the measure and level. |
| The question took too many steps. | **Ask this dashboard** needed more than it may run. | Ask a narrower question. |
| Your saved views couldn't be read | Your user settings couldn't be loaded. | Reload the page; ask an administrator if it persists. |
| This server keeps only the latest save of each file | Repository versioning is off. | Ask an administrator. |
| Links on members … aren't carried over. (import) | A Dashboard Designer feature with no Studio equivalent. | Rebuild it with a linked dashboard. |

---

## For administrators

Administrators are users with **Administer Security**. Some settings are in the dashboard pages; the rest are in
`pentaho-solutions/system/studio-dashboards/settings.xml`. Changes to `settings.xml` apply when the server restarts.

### In the dashboard pages

| Where | What |
| --- | --- |
| Header → **Preview as role** | See this dashboard's data as a member of one role sees it. Nothing is saved; each preview is logged. A banner shows while it is on, with **Stop preview**. File or web page widgets are hidden in a preview. Filter value lists may still offer values the role can't see, but picking one returns only the role's rows. |
| Header → **Usage report** | Views, viewers, median and 95th-percentile load times, widgets never used, and filters used (names only, never the values), for the last 1, 7, 30 or 90 days, slowest dashboard first. Previews as role are listed too. |
| **Theme → Brand themes…** | Brand themes for every dashboard (see [Brand themes](#brand-themes-administrators)). |
| Data picker → **Only certified datasets (for everyone)** | When on, the dashboard builder offers only certified datasets. |
| Assistant dialogs → **Assistant settings** | The AI service, key and model (see [Turning it on](#turning-it-on-administrators)). |
| **Metrics catalog → Catalog settings** | **Certifying role** (besides administrators) and **Formula check time limit (seconds)** (30 by default). |
| **Source load time… → Manage load-time queries…** | SQL that reads when a source was last loaded, for example `SELECT MAX(LOAD_TS) FROM ETL_AUDIT`. Each runs as one SELECT, for at most 10 s, at most once a minute. Pick a connection whose database user can only read. **Test** runs it. |
| **⋯ → Sites that show your dashboards → Sites per dashboard** | Narrow which listed sites may show which dashboard (see below). |
| **⋯ → Sites that show your dashboards → Embed grants for sites (API keys)** | Grants for sites that show dashboards without sign-in, for a service identity or a named person (see below). |
| **Review settings saved before this update** | After an update, settings saved where authors could also change them stay off until an administrator reviews and restores them. A dashboard shows the waiting load-time queries only when it reads its source load time from one; a new dashboard doesn't mention them. They can also be restored from **Source load time…** when **A load-time query** is chosen. |

### Sites per dashboard

The server's list (`embed-host-origins`) says which sites may show dashboards at all. **Sites per dashboard** can only
narrow it:
- give a dashboard its own, shorter list of sites;
- tick **Only dashboards listed below** for a site, so it shows only the dashboards that name it.

A site that is no longer on the server's list is ignored. If the settings file can't be read, no dashboard may be shown
on another site until you **Start over with no sites per dashboard** or restore the file.

### Embed grants (API keys)

A grant lets a site's server show chosen dashboards without anyone signing in, using an API key. It is either for a
**service identity** (every visitor sees what that user sees) or for a **named person**, who must approve it first.

#### Service identities

1. Create a user for the site and give it the **Service Identity** role. It must not have Administer Security or
   Publish.
2. In **Embed grants for sites (API keys)**, choose **Add a service identity**. Fill in the **Service identity
   (user name)**, the **Dashboards** (one path a line), the **Sites that may show them**, the **Session length
   (hours)**, how long the **Grant lasts (days)** and, recommended, the **Addresses the site's server calls from** (one
   address or block a line, such as `203.0.113.0/24`).
3. Choose **New API key**. Copy it at once: it is shown only once and the server keeps no copy it could show again.
   Put it in the site's server.

The site's server asks for a launch token with `POST /pentaho/plugin/studio-dashboards/api/embed/issue`, the key in an
`Authorization: Bearer` header, and the dashboard's path and the site's origin in the body. The token then works like a
viewer-allowed token, as the service identity.

- **Replace** makes a new key; the old one keeps working for 0 to 7 days, as you choose. **Revoke** stops a key at once.
  **Delete** removes the grant and all its keys.
- Keys last 90 days by default (at most 365). Each grant may have 5 live keys, 100 dashboards, 20 sites and 20
  addresses; the server holds up to 50 grants.
- A grant with no address limit shows "No IP limit: any address with the key can use it" in red.
- If the identity gains a privileged role, the grant shows "can't be used" and stops working.
- If the key secret file (`embed-api-pepper`) is missing, no key works. Restore it from a backup, or revoke every key
  and make new ones.

#### A grant for a named person

1. Choose **Add a grant for a person**. Fill in the **Person (user name)**, the dashboards, the sites, the session
   length, how long the grant lasts and the **Addresses the site's server calls from**, which a person's grant
   requires. Choose **Send the request**.
2. The grant shows **For** the person and "Waiting for … to approve". It can't have keys yet, and you can't approve for
   the person. If the server can send mail and knows the person's address, they get a mail.
3. When the person approves, the grant shows "Approved on …". Make a key as for a service identity.

The server refuses a grant for a person who is disabled, holds the Service Identity role, holds Administer Security or
Publish, or can't read every dashboard. A person may have 20 requests waiting; a request lapses after 14 days.

- **Changing a grant.** Narrowing it (fewer dashboards, sites or addresses, shorter sessions, an earlier end) keeps
  the approval and its keys. Anything wider asks the person again, and the keys stop at once.
- **When it ends by itself.** It ends for good if the person ends it, declines it, or uses **Stop all of them now**;
  if they gain Administer Security, Publish or the Service Identity role; or if they are disabled or removed.
- **When the person's account changes.** If an administrator sets the person's password, changes their roles or their
  single sign-on link, the grant waits for the person's approval again. If the account is removed, or a new account
  takes the name, the grant ends.
- **Reminders.** An approved grant ending within 10 days shows "Ends on …" in your list and on the person's card.
  Renewing it is a new request.
- **Single sign-on.** For a person who signs in through an identity provider, approving needs a sign-in there in the
  last 5 minutes. This needs the helix-sso version that offers a fresh sign-in.
- **Audit.** The embed audit log records each request, change, approval (with what was approved and each dashboard's
  last-modified time), password check (only "ok" or "failed"), decline and end. It never records a key, token or
  password.

### settings.xml

| Setting | Default | What it does |
| --- | --- | --- |
| `embed-allowed-hosts` | empty | Web sites that **File or web page** widgets may show, comma-separated (`example.com`, `*.example.com`). Empty: any `https` site. Plain `http` sites only when listed. |
| `embed-host-origins` | empty | Exact origins (`https://portal.example.com`) of sites that may show dashboards in their pages. No wildcards or paths. Empty: only pages on this server. |
| `embed-token-minutes` | 0 (off) | How long a cross-domain token lasts before the page renews it; at most 60. 10 is a good start. |
| `embed-token-max-hours` | 8 | How long a page can keep showing a dashboard after the viewer allowed it; at most 24. |
| `result-cache-seconds` | 300 | How long widget results are kept; 0 turns the cache off. |
| `result-cache-megabytes` | 64 | Memory for all cached results; the least recently used go first. |
| `result-cache-entry-kilobytes` | 2048 | Results larger than this aren't kept. |
| `result-cache-scope` | `user` | `user`: shared by a user's sessions; `session`: only within one session (for schemas or models that read session variables). |
| `event-publisher-roles` | empty | Roles that may publish events besides administrators, for example a data-load job's service account. |
| `live-channels` | empty | Live tile channels and the roles that may watch them: `orders:Sales\|Operations, temps:Authenticated`. |
| `events-poll-seconds` | 5 | How often cache flushes, model changes and file changes are looked for. |
| `events-max-streams` | 50 | Event streams open at once; more fall back to timers. |
| `events-stream-minutes` | 10 | A stream's length; the browser reconnects and misses nothing. |
| `usage-days` | 90 | Days of usage records kept. |
| `usage-events-per-user-day` | 5000 | Usage records one user may add in a day. |
| `usage-day-megabytes` | 50 | A day's usage file stops growing at this size. |
| `pdf-chart-engines` | 2 | Charts drawn at once for PDFs (each takes about 25 MB while it draws). |
| `pdf-chart-wait-seconds` | 10 | How long a PDF waits for a free engine before it prints the table instead. |
| `pdf-chart-timeout-seconds` | 10 | A chart taking longer prints as its table. |
| `pdf-chart-max-instructions` | 2000000000 | The same limit, counted in script instructions. |
| `pdf-chart-max-cells` | 50000 | Charts with more cells print as their table. |
| `comments-max-chars` | 2000 | Longest comment. |
| `comments-per-user-day` | 50 | Comments a user may add in a day (UTC). |
| `comments-mentions-per-comment` | 10 | People one comment may mention. |
| `comments-emails-per-user-day` | 20 | Mention emails one user's comments may send in a day. |
| `comments-per-dashboard` | 1000 | Comments a dashboard holds, deleted ones included. |
| `comments-anchor-checks-per-request` | 200 | Points checked as the viewer in one request; comments past this are held back. |
| `alert-threshold-low` / `-medium` / `-high` | 5 / 3.5 / 2.5 | How far from normal (a robust z score) a value must be at each sensitivity. |
| `alert-min-history` | 8 | Earlier periods a series needs before it can be judged. |
| `alert-recent-periods` | 12 | Periods the baseline uses when there aren't enough earlier seasons. |
| `alert-min-seasons` | 3 | Earlier seasons needed for a seasonal baseline. |
| `alert-flat-change` | 0.5 | For a flat history: the change (0.5 = 50%) that counts as unusual. |
| `alert-max-per-user` | 20 | Alerts a user may have. |
| `alert-evaluations-per-hour` | 60 | Alert runs per user per hour, **Test now** included. |
| `alert-previews-per-hour` | 20 | **Test now** runs per user per hour. |
| `alert-group-roles` | empty (none) | Roles that may be used as alert groups. |
| `alert-group-max-members` | 50 | A group with more members doesn't run. |
| `alert-group-max-per-creator` | 3 | Group alerts one person may have. |
| `alert-group-evaluations-per-hour` | 300 | Member checks for the whole server per hour. |
| `metrics-usage-refresh-minutes` | 5 | How old the "where it's used" index may get before it is built again. |
| `metrics-usage-max-files` | 20000 | A scan stops after this many files (the index is then partial). |
| `metrics-usage-max-seconds` | 60 | A scan stops after this long. |
| `metrics-usage-checks-per-request` | 1000 | Files one request checks as the caller. |

Other things an administrator manages:
- **Email** for schedules, alerts and mentions uses the server's own email settings (**Administration → Mail server**).
- **Events from data loads.** A job can tell open dashboards that new data arrived:
  `POST /pentaho/plugin/studio-dashboards/api/events` with `{"event":"nightly-load"}`. A dashboard file whose
  `refresh.onEvent` names that event (for example `"refresh": {"onEvent": "nightly-load"}`) refreshes when it comes. Such
  a dashboard also refreshes the widgets concerned when the cube's cache is flushed, a model changes or a widget's file
  is saved.
- **Live tiles** are set in the dashboard file: a KPI widget with `"live": {"channel":"orders", "points":120}`. Points
  are posted as `{"channel":"orders","value":12.5}`.
- **Emptying the result cache**: `DELETE /pentaho/plugin/studio-dashboards/api/query/cache`.
- **Audit log.** Previews as role, metric certification, comment deletes and every embed token issued, used, refused
  or stopped go to the `helix.audit.studio-dashboards` loggers. Secrets are never logged.
- Comments, metrics, usage records and embed settings are kept on the server's file system under
  `pentaho-solutions/system/`, outside the repository.

---

## Troubleshooting and FAQ

**A widget shows an error instead of data.**
Open its menu → **Open in editor** to see the file's own error. If it says you can't open it, ask the file's owner for
read access.

**My filter doesn't change a widget.**
The widget isn't listening to it. In Edit mode, open the widget's **Settings… → Interactions** and add the parameter
under **Listen to a parameter**, or use **Add a filter for…**, which connects widgets for you.

**A filter list is missing values.**
Lists load 500 values at a time; type in **Search…** to find others. If the filter is **Narrowed by** another, it only
offers values that go with that filter's choice.

**The numbers are old.**
Check the **as of** time on the widget. **cached** means it came from the result cache; **Refresh** runs it again.
**Stale** with "the source was loaded … ago" means the data itself is old.

**The PDF doesn't look like the screen.**
PDFs run the saved dashboard as the schedule's owner, with the schedule's values. Save the dashboard, check **Values
for this schedule**, and check that the owner can see every source.

**My alert never sends anything.**
That's normal while nothing is unusual. Use **Test now** to see what it finds. A series needs 8 earlier periods before
it can be judged. Check that the dashboard is saved and your address is right.

**Can I see another member's alert values?**
No. Group alerts run as each member. You see counts only.

**Why can't I mention anyone?**
Only people who can change the dashboard's sharing can mention others.

**Someone else's dashboard shows in a portal. How do I stop it?**
**⋯ → Sites that show your dashboards → Stop all of them now** stops every site showing your dashboards. An
administrator can remove the site from the server's list.

**Version history is empty.**
The server keeps only the latest save of each file. Ask your administrator about repository versioning.

**Can a dashboard show data I can't see elsewhere?**
No. Every query runs as you (or, for schedules and alerts, as their owner or each group member), with the same
permissions and row security as anywhere else in Helix.

---

## Quick reference

| Task | Where |
| --- | --- |
| Find anything | ⌘K / Ctrl+K |
| New analysis, report or dashboard | **New** button → Analysis / Report / Dashboard |
| A first dashboard in one click | Edit → **Add widget → Start from a cube or model…** |
| A chart without saving an analysis | Edit → **Add widget → Chart or table from data…** |
| Shared filter across widgets | Edit → **Add widget → Filter for a level or column of this data…** |
| Filters in one compact row | A card container with filters set to **Show the label beside the box** |
| Same period on every widget | Edit → **Data → Add a period control** |
| Phone layout | Edit → **Layout → Phone** |
| Share a filtered view | **⋯ → Copy link to this view (with filters)** |
| Open a dashboard with my filters | Bookmark button → **Open the dashboard with this view** |
| PDF every Monday | **Schedule…** → Weekly, Mon |
| Tell me when something is unusual | Widget **⋮ → Alert me…** |
| Comment on a number | Click it → **Comment on this point…** |
| Shared measure definitions | Edit → **⋯ → Metrics catalog** |
| Go back to an older version | **⋯ → Version history** |
| Show on a wall screen | **⋯ → Kiosk mode (wall screen)** |
| Undo / Redo | Ctrl+Z / Ctrl+Shift+Z |
| Save | Ctrl+S |
