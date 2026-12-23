# Studio Dashboard: user guide

Studio Dashboard replaces Dashboard Designer. A dashboard puts saved analyses, reports, KPI tiles, filters and
text on a grid. Filters and clicks drive every widget at once, and the dashboard prints to PDF on a schedule.

Analytics Studio has four parts that work together. A dataset published in Data access becomes a **reporting
model**, which Studio Report uses, and a **cube**, which Studio Analysis uses. Studio Dashboard puts saved
analyses and reports side by side. Each part has its own guide:

| Tool | What it's for | Guide |
| --- | --- | --- |
| Data access | Connections and datasets | `data-access/docs/user-guide.md` |
| Studio Analysis | Charts and pivot tables on a cube (`.xview`) | `pentaho-analytics-studio/docs/user-guide.md` |
| Studio Report | Table reports on a reporting model (`.xtable`) | `pentaho-studio-reporting/docs/user-guide.md` |
| Studio Dashboard | Dashboards built from analyses and reports (`.xboard`) | this page |

> The screenshots were taken on a Pentaho Server 11.1 test server with the SteelWheels sample data and two
> made-up demo companies: *Flowboard*, a SaaS business, and *Meridian Health*, a health system. Which buttons you
> see depends on your permissions. If a button in this guide is missing for you, ask your administrator.

---

## Getting started

### Signing in and the console

1. Open `https://<your-server>/pentaho/Login` and sign in with your Pentaho user name and password.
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
- **Studio Analysis**, **Studio Dashboard** and **Studio Report**

![The New menu](images/console-new-menu.jpg)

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
**View** mode for reading. Switch to **Edit** with the toggle at the top right if you have permission to change
the file.

---

## Reading a dashboard

![A dashboard in View mode: Flowboard SaaS Metrics](images/dashboard-view.jpg)

- Each widget shows when its data was fetched ("as of 05:51 AM"). Its **⋮** menu refreshes or opens it.
- **Refresh all** (↻) reloads every widget.
- **Copy link to this view (with filters)** (🔗) copies a link that reopens the dashboard with your current
  filters. Your choices are also kept in the address bar, so you can bookmark a filtered view.

### Filters and click-to-filter

Filter controls narrow every widget that listens to them. Clicking a bar, point or row also opens a menu:
- **Filter the dashboard by …**: sets a filter for the whole dashboard.
- **Drill down to …**
- **Show details**

![Clicking a bar: filter the dashboard, drill down, or show details](images/dashboard-click-menu.jpg)

After you filter, the **Filtered by** bar at the top lists the active filters. Remove one with ✕, or choose
**Clear all**.

![The dashboard filtered by Classic Cars](images/dashboard-click-filter.jpg)

On charts you can also select several points at once: drag across the chart to select a range, use the lasso, or
Shift-click points.

### Drill down and details

**Drill down to Country EMEA** replaces the chart with the next level for that member. A breadcrumb
(*All Territory › EMEA*) takes you back up.

![The drill menu on a bar](images/dashboard-drill-menu.jpg)

![After drilling down: countries within EMEA, with the breadcrumb](images/dashboard-drill-down.jpg)

**Show details** opens a side drawer with the rows behind the number, up to the first 500. **Download CSV**
saves them. The rows follow every filter you see: several chosen values, left-out values, dates and rankings too. If a
filter keeps more than 1,000 members, the drawer names it and asks before it shows rows without it.

![Details: the rows behind a number](images/dashboard-details.jpg)

### Pages, sections and containers

Large dashboards are organized in three ways:
- **Pages** appear as tabs, for example *Overview*, *Details* and *Views*.
- **Section headings** (⌄ *Detail by year*) fold the widgets beneath them.
- **Containers** group widgets in a card, or in tabs of their own (*By line*, *Trend*).

![A folding section on the Details page](images/dashboard-pages-details.jpg)

![A container with its own tabs on the Views page](images/dashboard-pages-views.jpg)

### Time periods and comparisons

When a dashboard has a **period control**, every time-aware widget shows the same period.

The period can be:
- Last 7, 30 or 90 days;
- Month, Quarter or Year to date;
- a custom range.

It can be compared with:
- **vs previous period**;
- **vs same period last year**.

An **As of** date lets you look at the dashboard as it was on an earlier day. The bar shows the exact dates being
compared.

![A dashboard showing Quarter to date vs the same period last year](images/dashboard-period.jpg)

### KPI tiles

A KPI tile shows one number for the latest period. It can show:
- a comparison: previous period, a year earlier, or a target;
- the change in % and in units;
- a sparkline;
- status colors.

![KPI tiles beside a chart and a grouped report](images/dashboard-kpi.jpg)

![One KPI tile: sales vs a year earlier](images/dashboard-kpi-tile.jpg)

### What-if sliders

A **what-if** slider changes a number that calculated measures use, for example *Price change % = +5*. Projected
figures update as you drag. The slider's value appears in the **Filtered by** bar like any filter.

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

### Data freshness

Widgets can warn you when their data is older than a set age. A dashboard can also show when the source was last
loaded, from a time an administrator configures.

### Comments on data points

You can comment on a bar, a point or a cell: the comment is pinned to the widget, the measure, the members (or column
values) and the period, not to the filters, so it stays on its point when you change an unrelated filter. Replies
are one level deep.

- **Who sees a comment.** Only people who can open the dashboard, and only if they can see the commented point
  themselves: before a comment is shown, its point is checked as the viewer. Someone whose role hides that point gets
  nothing about it, not even a count.
- **Your words are shared as you wrote them.** A comment is plain text in the author's own words. No measured value is
  stored with it, but if you type a number into the comment, everyone who can see that point reads it.
- **@mentions.** People who can change the dashboard's permissions, and administrators, can mention others; the list
  only offers people who can open the dashboard. A mention shows in the mentioned person's notifications in the app and,
  if the server's email is set up, sends an email that says only who mentioned them, on which dashboard, with a link.
  The address comes from the email the user set in their own settings, which nobody checks.
- **Deleting.** You can delete your own comments; people who can change the dashboard's permissions and administrators
  can delete any. Every delete is recorded in the audit log.
- **Limits.** Comments are at most 2,000 characters; each person can add 50 a day and mention up to 10 people in one;
  a dashboard holds up to 1,000. Administrators can change these in `settings.xml`.
- Comments aren't printed in PDFs. They follow the dashboard when it is renamed or moved, and are removed when it is
  deleted for good (a dashboard in the trash keeps them).

### Saved views

The bookmark button in the header keeps your own named sets of filters for a dashboard.

![The saved views menu, with a view's own menu open](images/dashboard-saved-views.jpg)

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

### On a phone or tablet

On a phone, widgets stack in one column and the filters move into a **Filters** sheet. Choose **Show results** to
apply them.

<p align="center"><img src="images/dashboard-phone.jpg" width="300" alt="A dashboard on a phone">&nbsp;&nbsp;<img src="images/dashboard-phone-filters.jpg" width="300" alt="The Filters sheet on a phone"></p>

## Building a dashboard

Choose **New → Studio Dashboard**, or switch an existing dashboard to **Edit**.

![A dashboard in Edit mode](images/dashboard-edit.jpg)

In Edit mode:
- Drag a widget by its title bar (⋮⋮) and resize it from its corner.
- Each widget's **⋮** menu has **Settings…**, **Open in editor**, **Refresh**, **Duplicate** and **Remove**.

The edit toolbar, left to right:

| Button | Purpose |
| --- | --- |
| New, Open…, Save, Save as…, Undo, Redo | File and history |
| **+ Add widget** | Adds a widget (see below) |
| **Auto refresh** | Reloads the whole dashboard every 30 s to 1 h |
| **Data freshness** | Warns when data is older than 5 min to 1 day; **Source load time…** shows when the source was last loaded |
| **Desktop / Tablet / Phone layout** | Switches which device's layout you are arranging |
| **Add a period control** | Adds the shared period bar for time-aware widgets |
| **Import Dashboard Designer file** | Converts an old Dashboard Designer dashboard |
| **Theme** | Light, Dark, Slate or Ocean |

### Widgets

Choose **+ Add widget**:

![The Add widget menu](images/dashboard-add-menu.jpg)

| Widget | What it shows |
| --- | --- |
| **Ask for a widget (describe it in words)…** | The assistant builds a widget from a sentence (see 5.4). |
| **Start from a cube or model (a first dashboard)…** | A whole starter dashboard in one click (see 5.3). |
| **Analysis (chart or pivot)** | A saved analysis. **Show as** can override its chart type. |
| **Report (table)** | A saved report: a Studio report (`.xtable`), or a Report Designer file (`.prpt`) made in Quick. |
| **KPI tiles** | One measure with a comparison, a sparkline and status colors. |
| **Filter control** | A drop-down, list, radio buttons, buttons, check boxes, text, date, date range, relative period, number range or what-if slider. |
| **Text** | Formatted text. `{parameter}` shows a filter's current value. |
| **Pentaho content or web page** | Another Pentaho report, or an allowed web page. |
| **Section heading** | A heading that folds the widgets below it. It can start folded. |
| **Container** | A card, or a set of tabs, holding its own grid of widgets. |

A `.prpt` shows as a table when it was made in Quick and its data wasn't changed in Designer. Its filters, links and
details then work as for an `.xtable`, and viewers need only read access to the file. Any other `.prpt` shows with a
**Pentaho content** widget instead. When Quick reports are `.prpt` files on the server
(`studio.reporting.quickInPrpt`), **Save as file…** on a table and the Dashboard Designer import make `.prpt` files, not
`.xtable` files.

### Widget settings

Choose **⋮ → Settings…** to set:
- the **Title**, and whether it shows;
- the **Source file**, with **Browse…** to choose it;
- **Show as**, to override the chart type;
- **Show an insight under the chart**;
- **Interactions**: **Listen to a parameter** for filters this widget obeys, and **On click, set** for the filter
  a click on this widget sets;
- the widget's own **Auto refresh**.

![Widget settings](images/dashboard-widget-settings.jpg)

### Pages, sections and containers

- **Add page** (beside the page tabs) creates a page. The page menu renames, reorders or deletes it.
  Double-click a tab, or press F2, to rename it.
- Deleting a page moves its widgets to the page beside it.
- Removing a container moves its widgets back onto the page.

### Parameters

Filters set **parameters**, and widgets listen to them. You don't need to name them yourself:
**Add widget → Filter for a level or column of this data…** (or **Add a filter for…** in the Parameters dialog)
lists the levels of the cubes and the columns of the models this dashboard's widgets use.

![Adding a Territory filter: it will filter both charts and the report](images/dashboard-add-filter-for.png)

Pick one, for example **Markets › Territory**. Studio Dashboard then:
- adds a Territory filter at the top of the page;
- makes every widget whose data has that level listen to it;
- includes report columns with the same name.

You can untick any widget before choosing **Add filter**. Date and number columns get a range control.

**Parameters** in the toolbar lists the dashboard's parameters.

![The Parameters dialog](images/dashboard-parameters.png)

For each parameter you can:
- see where it's used: the filter that sets it, the widgets it filters, and where its value is shown;
- set its **label**, which the "Filtered by" bar and schedules show;
- set its **default**, the value viewers start with. **Use current value** takes what you have chosen in the
  dashboard now; **Clear (All)** starts on everything. A link that carries filters, and a viewer's own default saved
  view, still come first;
- **rename** it. The new name is used everywhere the dashboard names it, including `{name}` in text. What-if values
  keep their name, because analyses' formulas use it;
- **remove** it when nothing uses it, or remove all unused parameters at once.

Changes apply when you choose **Apply**, and **Undo** reverses them.

**Filters apply** at the top of the dialog sets when filter changes take effect:
- **As viewers choose them** (the default): each change re-runs the widgets.
- **When viewers press Apply**: changes wait until Apply, so someone can change several filters and run the
  widgets once. This suits heavy dashboards. A bar shows how many changes are waiting, with **Apply** and
  **Reset**. Clicking a chart, clearing a chip, choosing a saved view and the period control still apply at once.

### Filters in embedded Pentaho content

A **Pentaho content** widget can pass the dashboard's filters to the report or file it shows. In its settings,
**Pass filters to this content** maps each dashboard parameter to one of the content's own parameters. For a
Pentaho report (`.prpt`), the list offers the report's parameters by name.

![Passing Territory and Years to a report's Region and Year parameters](images/dashboard-content-filters.png)

- By default, values are matched to the report's own choices by label. For example, the dashboard's "EMEA" becomes
  whatever value the report uses for EMEA. You can send the caption, the member key or the unique name instead.
- Dates and numbers are sent as plain values. A date range sends its start, and its end too if you name a second
  parameter.
- A filter set to All sends nothing, so the content uses its own default.
- **Hide the content's own prompts** removes the report's prompt panel, since the dashboard's filters drive it.

The content reloads whenever a mapped filter changes.

### Linked dashboards

An analysis or report widget can open another dashboard, a Studio analysis or a Studio report when someone clicks it. For example, clicking a territory on
a summary can open a territory detail dashboard filtered to that territory. In the widget's settings, under
**Open a dashboard on click**, choose:
- the dashboard, analysis (`.xview`) or report (`.xtable`) to open;
- which of its parameters the clicked value sets: for an analysis, one of its prompts (filters marked **Ask viewers**); for a report, one of its prompts;
- where it opens: **this tab**, with a "Back to …" link that returns to this dashboard with its filters, **a new tab**,
  or **a side panel** beside this dashboard;
- any of this dashboard's filters to pass on as well, for example the year.

Clicking a member, a point or a report row then offers **Open <dashboard> for <value>**.

![A territory detail dashboard opened in a side panel from the summary](images/dashboard-linked-panel.png)

### Layouts for tablets and phones

Tablet and phone layouts are made automatically from the desktop layout, in reading order. To change one, choose
**Tablet** or **Phone** in the toolbar and drag or resize there. From then on that device keeps its own layout,
until you choose **Back to automatic**.

![Arranging the tablet layout](images/dashboard-tablet.jpg)

### Period control and freshness

**Add a period control** puts the period bar at the top. It has:
- the period;
- the comparison;
- the **As of** date;
- **Remove period**.

![The period control in Edit mode](images/dashboard-period-edit.jpg)

![Data freshness settings](images/dashboard-freshness.jpg)

### Where a metric is used

In the **Metrics catalog**, each metric has **Where it’s used**. Open it to see the dashboards that use the metric,
either in a widget built on the dashboard or in a saved analysis a widget shows. Each one is a link that opens the
dashboard. Saved analyses that use the metric are listed after them. Only files you can open are listed and counted.
Certifiers and administrators also see how many more use it that they can’t open, but never which ones.

The list comes from an index the server builds in the background and refreshes every few minutes (the
`metrics-usage-*` settings in the plugin's `settings.xml`), so a dashboard saved in the last few minutes may be
missing. The list says when the index was made.

### Metrics on report models

A metric can also be on a report model. In the **Metrics catalog**, choose **New metric**, then **A report model**.
Give it **Inputs**: each input is a column of the model and how it's added up (sum, average, count, distinct count,
minimum or maximum), with a short name. The **Formula** uses the inputs by name in square brackets, for example
`([revenue] - [cost]) / [revenue]`. It's worked out on each row of a chart after the inputs are added up, so a
margin by region divides each region's totals. Formulas may use arithmetic and logical, maths and information
functions (IF, AND, OR, ABS, MIN, MAX, SUM and so on); functions that reach files, other queries or the environment
aren't allowed.

When you save, the inputs are queried and the formula is tried as you, so every input must be a column you can see.
In a model chart, **Metrics** under the measures lists the model's metrics; the chart shows the metric's value
only. Its inputs are read as the person viewing the chart (or the schedule's owner) and never sent to the browser,
so someone who can't see one of the input columns gets an error instead of a value. Drafts, certification, names
and permissions work as for cube metrics. Charts can't be sorted by a metric yet, and **Chart → Table** leaves
metrics out.

## Start from a cube or model

**Add widget → Start from a cube or model…** builds a first dashboard for you.
1. Choose a cube or reporting model.
2. Choose **Create dashboard**.

![Starting a dashboard from the SaaS Revenue cube](images/dashboard-starter.jpg)

**From a cube**, you get:
- filters for small levels;
- KPI tiles compared with a year earlier;
- a monthly trend;
- a breakdown by the main dimension;
- a top 10.

**From a reporting model**, you get:
- filters for short lists;
- totals by the main text columns;
- a top 10;
- the latest rows.

The analyses and reports are saved as normal files beside the dashboard, or in your home folder if the dashboard
isn't saved yet. If the dashboard already has widgets, the starter goes on a new page.

## Ask for a widget

**Add widget → Ask for a widget…** builds a widget from a sentence, such as *"Sales by territory for the last 4
quarters as a stacked column"*.
1. Pick the cube or reporting model.
2. Describe the widget.
3. Choose **Build widget**.

The result is a normal analysis or report, opened with its settings so you can check it.

![The assistant settings an administrator sees](images/dashboard-assistant-admin.jpg)

What to know about the assistant:

- **Turning it on.** Until an administrator turns it on, administrators see the setup shown above and other people
  see that it is off. The administrator chooses:
  - **Let users ask for widgets**;
  - the service: Anthropic (Claude) or OpenAI;
  - the API key, which is never shown again after saving;
  - the model, from a list of those the key can use. **Type a name…** takes any other model ID.

  **Save** first asks the provider whether the key works and can use the model. If not, nothing is saved and the
  dialog says why. The check only looks the model up; it doesn't generate text and costs nothing. An OpenAI key with
  restricted permissions needs read access to models.
- **Privacy.** The assistant sees only the source's names, captions and data types, never its data. The server
  reads them with your permissions, so the assistant only works on sources you can open.
- **Safety.** The assistant never writes MDX or SQL. Your widget's query runs as you.
- **Limits.** Each person can make 30 requests an hour, and every request is logged.
- **Worded insights.** If an administrator also turns on **Let the assistant word insights under charts**, captions
  can be worded by the AI. That sends aggregated chart values and their labels to the provider, so it is off by
  default. A worded caption that contains any number not in the computed facts is replaced by the standard wording.

---

## Scheduling

Choose the calendar icon (**Schedule…**) in the toolbar.

![Scheduling a dashboard: the period is set for this schedule](images/dashboard-schedule.jpg)

1. Set the **Schedule name**.
2. Set **Repeat**: Once, Daily, Weekly (pick the days) or Monthly. Then set the starting date and the time.
3. Choose **Save output to folder** and the **Format**: PDF.
4. Under **Values for this schedule**, set filter and period values for this schedule only. **Reset to saved** goes
   back to the file's own values.
5. Tick **Also email the result** to send it to a list of addresses.
6. Choose **Create schedule**.

The schedule runs the saved version of the file, so save first. Manage all schedules in the console under
**Schedules**.

A chart or KPI tile you built in the dashboard on a cube is rebuilt on the server for every PDF, from its settings and
the cube as the schedule's owner sees it. What you saved with the dashboard doesn't decide the query. If a chart can't
run, for example because it uses a level the owner can't see, or a calculated measure whose formula isn't a single
expression (no comments, semicolons, commas outside brackets, or `LookupCube`), the PDF says why in the chart's place.
A relative date filter with no fixed date counts back from the day the PDF is made, in the schedule's time zone, or the
server's if it has none. This also applies to saved analyses on the dashboard, and the PDF names the periods they cover.

If the PDF says that a widget's rows may not match the screen, save its analysis again, and then the dashboard. The
email says so too, and your **Schedules** page shows a note until a run without the problem.

The PDF prints each page under its title, with sections and containers laid out. An analysis shown as a table prints as on
screen, with its subtotals, total columns, formats and colors. Only its first 25 rows print.

A table you built in the dashboard prints as it looks on screen: each column's number and date format, its own style,
and its conditional formatting (colour rules, colour scales, data bars and trend icons). Numbers and dates are written
as US English writes them, since a PDF has no reader's language. Groups print as leading columns, and the PDF shows
the first rows of a long table.

---

### Alerts for a group

An alert can go to a group (a role) instead of only you: in **Alert me…**, pick the group under **Who gets it**.
You can only pick groups you are a member of, and only groups an administrator has allowed (`alert-group-roles` in
the plugin's `settings.xml`; none are allowed until an administrator lists them).

Every member gets their own alert, worked out as them: only the values their own permissions and row security let
them see, sent to their own address. The email says who set up the alert and for which group, and has a link to
stop it; following the link shows a **Stop these alerts** button on the dashboard. Members who can't open the
dashboard get nothing. You never see other members' values: the schedule's log shows only how many members were sent
an alert, had nothing new, couldn't open the dashboard, had no address or stopped the alerts.

Limits: groups of more than 50 members don't run (`alert-group-max-members`), each person may have 3 group alerts,
and each member's check counts toward your alerts' hourly limit and a limit for the whole server.

## Show a dashboard in another web page

A portal or intranet page can show a dashboard, set its filters, and hear when a viewer filters or clicks it.

**An administrator allows the web site first.** In `pentaho-solutions/system/studio-dashboards/settings.xml`, list the
site's exact origin in `embed-host-origins`, for example `https://portal.example.com` (several are separated by
commas; no wildcards or paths). Until a site is listed, a dashboard can't be shown in its pages.

**Sign-in.** The dashboard uses the viewer's Pentaho session, so the page must be on the same site as the server, for
example `portal.example.com` beside `helix.example.com`, and the viewer must be signed in to Pentaho. A site on
another domain uses a token instead: see [A site on another domain](#a-site-on-another-domain).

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
Pentaho session. It shows the dashboard with a short-lived token instead, after the viewer allows it.

**An administrator turns it on.** In the same `settings.xml`, list the site in `embed-host-origins` and set
`embed-token-minutes` (how long a token lasts before the page renews it; 10 is a good start, at most 60). It's off
(0) until then. `embed-token-max-hours` (8 by default, at most 24) is how long a page can keep showing a dashboard
after the viewer allowed it; then it asks again.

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
- **What it shows.** The dashboard as the server draws it for that viewer, with its default filter values, the same
  as in a scheduled PDF, with a *Refresh* button. Filters, clicks, `setParameters()` and `refresh()` are for pages on
  the same site only, for now.
- **What the site gets.** Nothing but the picture of the dashboard. It can't change anything or open anything else,
  and it sees only what the viewer can see. The server checks on every request that the site is still listed, the
  viewer still exists and can still open the dashboard, and the dashboard is still the same file.
- **Stopping it.** In any dashboard, the globe button *Sites that show your dashboards* lists the allowed sites and
  stops every site showing one of yours at once; each must ask again. An administrator can do this for any user,
  and takes a site off `embed-host-origins` to stop it for everyone.
- **Behind the scenes.** The window gives the token only to the site that asked, and only with the random number the
  page sent with its request; the token works once, for a minute, for that viewer, that dashboard and that site. The
  frame takes it only from the page around it and trades it for a 10-minute token that it renews, without cookies.
  The signing keys stay on the server (`system/studio-dashboards-settings/embed-keys.json`) and change every 30 days.
  Every token issued, used, refused or stopped is written to the `helix.audit.studio-dashboards.embed` log, without
  the token itself.

---

## What to expect

- **You see only what you may see.** Every widget queries as you, under your server permissions and each
  dataset's row-level security.
- **Widgets you can't open.** A widget whose file you can't open shows an error instead of data.
- **Plugins needed.** Analysis widgets need Studio Analysis installed, and report widgets need Studio Report.
- **Buttons depend on your role.** Setting up the assistant is limited to administrators.
- **Old content.** Dashboard Designer dashboards can be imported (**Import Dashboard Designer file**).

---

## Quick reference

| Task | Where |
| --- | --- |
| Find anything | ⌘K / Ctrl+K |
| New analysis, report or dashboard | **New** button → Studio Analysis / Report / Dashboard |
| Shared filter across widgets | Dashboard → **Add widget → Filter control**, then each widget's **Interactions** |
| Same period on every widget | Dashboard → **Add a period control** |
| Phone layout | Dashboard Edit → **Phone layout** |
| Share a filtered view | Dashboard → 🔗 **Copy link to this view** |
| Open a dashboard with my filters | Dashboard → bookmark button → **Open the dashboard with this view** |
| PDF every Monday | **Schedule…** → Weekly, Mon |
| Undo / Redo | Ctrl+Z / Ctrl+Shift+Z |
| Save | Ctrl+S |
