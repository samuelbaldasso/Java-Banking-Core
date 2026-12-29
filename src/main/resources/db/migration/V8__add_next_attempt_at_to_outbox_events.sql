-- Exponential backoff: a failed event is not sent again before this time
ALTER TABLE outbox_events
    ADD COLUMN next_attempt_at TIMESTAMP WITH TIME ZONE;

COMMENT ON COLUMN outbox_events.next_attempt_at IS 'Earliest time of the next attempt; null if the event never failed';
