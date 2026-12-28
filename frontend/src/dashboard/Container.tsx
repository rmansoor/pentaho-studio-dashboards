/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { useState, type ReactNode } from 'react';
import ReactGridLayout, { useContainerWidth, type Layout } from 'react-grid-layout';
import { cx } from '@studio/common/components/ui';
import type { DashboardBreakpoint, DashboardLayoutItem, DashboardWidget } from '@studio/common/lib/types';
import { COLS, autoLayout } from './responsive';
import { dashboardTexts as t } from '../i18n/dashboard';
import { withNode } from './withNode';

/** The drag handle of widgets inside a container: not the page grid's, so dragging one doesn't drag the container. */
export const INNER_HANDLE = 'inner-drag';

/**
 * A container widget's body (CWBA-150): its own 12-column grid of widgets, as a card or under a tab strip. On a
 * tablet or phone the tab's widgets are stacked as on the page (worked out from the desktop arrangement); they are
 * arranged in edit mode on desktop.
 */
export function ContainerBody({ widget, edit, bp, rowHeight, byId, renderCard, onLayout }: {
  widget: DashboardWidget;
  edit: boolean;
  bp: DashboardBreakpoint;
  rowHeight: number;
  byId: Map<string, DashboardWidget>;
  renderCard: (w: DashboardWidget) => ReactNode;
  onLayout: (tabId: string, items: DashboardLayoutItem[]) => void;
}) {
  const tabs = widget.container?.tabs ?? [];
  const [active, setActive] = useState(0);
  const tab = tabs[Math.min(active, tabs.length - 1)];
  const { width, containerRef, mounted } = useContainerWidth();
  if (!tab) return null;
  const items = tab.layout.filter((it) => byId.has(it.i));
  const shown = bp === 'lg' ? items : autoLayout(items, bp);
  const layout: Layout = shown.map((it) => ({ ...it, minW: Math.min(2, COLS[bp]), minH: byId.get(it.i)?.prompt?.inline ? 1 : 2 }));
  const arrange = edit && bp === 'lg';
  return (
    <div className="flex h-full flex-col">
      {widget.container?.style === 'tabs' && (
        <div role="tablist" aria-label={widget.title} className="flex shrink-0 gap-1 overflow-x-auto border-b border-line px-1">
          {tabs.map((x, i) => (
            <button key={x.id} role="tab" aria-selected={x.id === tab.id} onClick={() => setActive(i)}
              className={cx('-mb-px whitespace-nowrap border-b-2 px-2.5 py-1.5 text-xs font-medium', x.id === tab.id ? 'border-accent text-ink' : 'border-transparent text-ink-soft hover:text-ink')}>
              {x.title}
            </button>
          ))}
        </div>
      )}
      <div ref={containerRef} className="min-h-0 flex-1 overflow-auto" role={widget.container?.style === 'tabs' ? 'tabpanel' : undefined} aria-label={widget.container?.style === 'tabs' ? tab.title : undefined}>
        {!items.length ? (
          <p className="p-3 text-xs text-ink-soft">
            {edit ? withNode(t('container.empty', { target: '\u0000' }), <b>{tabs.length > 1 ? t('widgetMenu.moveIntoTab', { container: widget.title, tab: tab.title }) : t('widgetMenu.moveInto', { container: widget.title })}</b>) : t('container.nothing')}
          </p>
        ) : (
          mounted && (
            <ReactGridLayout
              key={`${tab.id}-${bp}`}
              width={width}
              layout={layout}
              gridConfig={{ cols: COLS[bp], rowHeight, margin: [8, 8] }}
              dragConfig={{ enabled: arrange, handle: `.${INNER_HANDLE}` }}
              resizeConfig={{ enabled: arrange }}
              onLayoutChange={(l) => arrange && onLayout(tab.id, l.map(({ i, x, y, w, h }) => ({ i, x, y, w, h })))}
            >
              {/* the card itself is the grid item (renderCard sets its key) */}
              {shown.map((it) => renderCard(byId.get(it.i)!))}
            </ReactGridLayout>
          )
        )}
      </div>
    </div>
  );
}
