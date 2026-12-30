/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

package com.crosswalkdata.studio.dashboards;

import org.pentaho.studio.common.ai.Chat;
import org.pentaho.studio.common.ai.ChatProvider;

import java.util.List;
import java.util.Map;

/**
 * The widget assistant's language model (CWBA-151) through the AI provider shared by all assistants (CWBA-967): the
 * provider, model and key are set once in the Console, under Administration, AI providers. The answer is held to the
 * source's JSON schema; mapping a request onto known names needs little thought, so the effort is low.
 */
final class SharedWidgetModel implements WidgetAssistant.Model {
  static final int MAX_TOKENS = 16000;

  private final ChatProvider provider;

  SharedWidgetModel( ChatProvider provider ) {
    this.provider = provider;
  }

  @Override
  public String complete( String system, String user, Map<String, Object> schema ) {
    Chat.Reply reply = provider.chat( new Chat.Request( system, List.of( new Chat.User( user ) ), List.of(), MAX_TOKENS, Chat.Effort.LOW, schema ) );
    if ( reply.stop() == Chat.Stop.REFUSED ) {
      throw new IllegalStateException( "The assistant declined this request." );
    }
    if ( reply.stop() == Chat.Stop.CUT ) {
      throw new IllegalStateException( "The assistant's answer was cut off." );
    }
    String text = reply.text();
    if ( text.isBlank() ) {
      throw new IllegalStateException( "The assistant returned no answer." );
    }
    return text;
  }
}
