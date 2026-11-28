package malkkeum.api.routes;

import java.util.Optional;

/**
 * Partner payout state machine. Money only moves along the edges in {@link #next}; every other (state, action) pair is
 * refused, and paid is terminal. rust: payout.rs.
 */
public final class Payout {
    private Payout() {}

    public enum State {
        REQUESTED("requested"), SENT("sent"), PAID("paid"), FAILED("failed");

        private final String text;

        State(String text) { this.text = text; }

        public String asStr() { return text; }

        public static Optional<State> parse(String s) {
            for (State st : values()) if (st.text.equals(s)) return Optional.of(st);
            return Optional.empty();
        }
    }

    public enum Action {
        /** Provider accepted the transfer (requested to sent). */
        ACCEPT,
        /** Money is confirmed moved: the owner confirmed a manual transfer, or the provider reports done. */
        CONFIRM,
        /** Not paid: provider declined, the owner marked it failed, or the provider reports failure. */
        REJECT,
        /** The owner re-queues a failed payout. */
        RETRY
    }

    /** The next state for {@code action}, or empty when the transition is not allowed. */
    public static Optional<State> next(State from, Action action) {
        return Optional.ofNullable(switch (action) {
            case ACCEPT -> from == State.REQUESTED ? State.SENT : null;
            case CONFIRM -> from == State.REQUESTED || from == State.SENT ? State.PAID : null;
            case REJECT -> from == State.REQUESTED || from == State.SENT ? State.FAILED : null;
            case RETRY -> from == State.FAILED ? State.REQUESTED : null;
        });
    }
}
