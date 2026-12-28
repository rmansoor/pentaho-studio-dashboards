/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { Fragment, type ReactNode } from 'react';

/**
 * A translated text with one element in it (CWBA-54): the text is made with the placeholder's value set to "\u0000",
 * which is replaced here by `node`, so each language can put the element where its word order needs it.
 */
export function withNode(text: string, node: ReactNode): ReactNode {
  const [before, ...rest] = text.split('\u0000');
  if (!rest.length) return text;
  return <Fragment>{before}{node}{rest.join('')}</Fragment>;
}
