package eu.siacs.conversations.xmpp;

import eu.siacs.conversations.crypto.axolotl.AxolotlService;

public interface OnKeyStatusUpdated {
	void onKeyStatusUpdated(AxolotlService.FetchStatus report);

	// Per-contact variant: fired as each contact's key fetch resolves, carrying
	// that contact's bare JID (null for updates not tied to a single contact).
	// Defaults to the report-only callback so listeners that don't need the JID
	// require no changes.
	default void onKeyStatusUpdated(AxolotlService.FetchStatus report, final Jid jid) {
		onKeyStatusUpdated(report);
	}
}
