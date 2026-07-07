/*
 * Copyright (c) 2017, Daniel Gultsch All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without modification,
 * are permitted provided that the following conditions are met:
 *
 * 1. Redistributions of source code must retain the above copyright notice, this
 * list of conditions and the following disclaimer.
 *
 * 2. Redistributions in binary form must reproduce the above copyright notice,
 * this list of conditions and the following disclaimer in the documentation and/or
 * other materials provided with the distribution.
 *
 * 3. Neither the name of the copyright holder nor the names of its contributors
 * may be used to endorse or promote products derived from this software without
 * specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND
 * ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
 * WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
 * DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE FOR
 * ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES
 * (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES;
 * LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON
 * ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
 * (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */

package eu.siacs.conversations.utils;

import com.google.common.base.Strings;
import eu.siacs.conversations.entities.Conversational;
import eu.siacs.conversations.entities.Message;
import eu.siacs.conversations.http.AesGcmURL;
import eu.siacs.conversations.http.URL;
import eu.siacs.conversations.ui.util.QuoteHelper;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.regex.Pattern;

public class MessageUtils {

    private static final Pattern LTR_RTL = Pattern.compile("(\\u200E[^\\u200F]*\\u200F){3,}");

    public static final String EMPTY_STRING = "";

    public static String prepareQuote(final Message message) {
        // View-once media is quotable, but never by its file URL — quote it as a
        // plain "One-time view · Photo"/"One-time view · Video" so the media never leaks
        // and the same text reads correctly in the preview, the bubble, and on
        // the wire. A retracted / deleted-for-me view-once (deleted with a
        // non-empty body) is a true retraction, not quotable as view-once — it
        // falls through to the generic handling like any other retraction.
        if (message.isViewOnce()
                && (!message.isDeleted()
                        || Strings.nullToEmpty(message.getBody()).isEmpty())) {
            final String mime = message.getMimeType();
            return (mime != null && mime.startsWith("video/"))
                    ? "One-time view · Video"
                    : "One-time view · Photo";
        }
        final StringBuilder builder = new StringBuilder();
        final String body;
        if (message.hasMeCommand()) {
            final String nick;
            if (message.getStatus() == Message.STATUS_RECEIVED) {
                if (message.getConversation().getMode() == Conversational.MODE_MULTI) {
                    nick = Strings.nullToEmpty(message.getCounterpart().getResource());
                } else {
                    nick = message.getContact().getPublicDisplayName();
                }
            } else {
                nick = UIHelper.getMessageDisplayName(message);
            }
            body = nick + " " + message.getBody().substring(Message.ME_COMMAND.length());
        } else {
            body = message.getBody();
        }
        for (String line : body.split("\n")) {
            if (!(line.length() <= 0) && QuoteHelper.isNestedTooDeeply(line)) {
                continue;
            }
            if (builder.length() != 0) {
                builder.append('\n');
            }
            builder.append(line.trim());
        }
        return builder.toString();
    }

    public static boolean treatAsDownloadable(final String body, final boolean oob) {
        final String[] lines = body.split("\n");
        if (lines.length == 0) {
            return false;
        }
        for (final String line : lines) {
            if (line.contains("\\s+")) {
                return false;
            }
        }
        final URI uri;
        try {
            uri = new URI(lines[0]);
        } catch (final URISyntaxException e) {
            return false;
        }
        if (!URL.WELL_KNOWN_SCHEMES.contains(uri.getScheme())) {
            return false;
        }
        final String ref = uri.getFragment();
        final String protocol = uri.getScheme();
        final boolean encrypted = ref != null && AesGcmURL.IV_KEY.matcher(ref).matches();
        final boolean followedByDataUri = lines.length == 2 && lines[1].startsWith("data:");
        final boolean validAesGcm =
                AesGcmURL.PROTOCOL_NAME.equalsIgnoreCase(protocol)
                        && encrypted
                        && (lines.length == 1 || followedByDataUri);
        final boolean validProtocol =
                "http".equalsIgnoreCase(protocol) || "https".equalsIgnoreCase(protocol);
        final boolean validOob = validProtocol && (oob || encrypted) && lines.length == 1;
        return validAesGcm || validOob;
    }

    public static String filterLtrRtl(String body) {
        return LTR_RTL.matcher(body).replaceFirst(EMPTY_STRING);
    }

    /**
     * Drop every line that is a quote-prefix line (starts with one or more
     * '>' characters, optionally separated by spaces) so the returned text
     * is what the user actually sees as the reply body. Used by message
     * search to filter out FTS hits whose only match is inside a quoted
     * passage — those messages don't visibly contain the search term and
     * surfacing them confuses the user.
     */
    public static String stripQuotedLines(final String body) {
        if (Strings.isNullOrEmpty(body)) {
            return body == null ? "" : body;
        }
        final StringBuilder out = new StringBuilder();
        for (final String line : body.split("\n", -1)) {
            int i = 0;
            // Skip leading horizontal whitespace.
            while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) {
                i++;
            }
            if (i < line.length() && line.charAt(i) == QuoteHelper.QUOTE_CHAR) {
                continue;
            }
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append(line);
        }
        return out.toString();
    }

    /**
     * Token-prefix substring check that matches FTS4's `term*` semantics:
     * returns true iff the haystack contains `prefix` (case-insensitive)
     * at a position preceded by a non-letter-or-digit character (or the
     * start). Used by the search post-filter to validate that a hit's
     * visible body really starts a token with the user's term, the same
     * way the FTS index does — so "horse" doesn't count as a match for
     * the query "se".
     */
    public static boolean visibleBodyMatchesTermPrefix(
            final String haystack, final String prefix) {
        if (Strings.isNullOrEmpty(haystack) || Strings.isNullOrEmpty(prefix)) {
            return false;
        }
        final String hay = haystack.toLowerCase(java.util.Locale.ROOT);
        final String needle = prefix.toLowerCase(java.util.Locale.ROOT);
        int idx = 0;
        while ((idx = hay.indexOf(needle, idx)) != -1) {
            if (idx == 0 || !Character.isLetterOrDigit(hay.charAt(idx - 1))) {
                return true;
            }
            idx++;
        }
        return false;
    }

    public static boolean unInitiatedButKnownSize(Message message) {
        return message.getType() == Message.TYPE_TEXT
                && message.getTransferable() == null
                && message.isOOb()
                && message.getFileParams().size != null
                && message.getFileParams().url != null;
    }
}
