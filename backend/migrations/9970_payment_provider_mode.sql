-- Toss test keys and live keys of one merchant see different payments: a live key cannot read or refund a payment
-- made with a test key. provider_mode says which keys made the payment ('test' or 'live'). NULL: made with the keys
-- saved now. The server fills it before the saved Toss keys change mode or are cleared, so moving the payment card
-- from test to live keys compares like with like, and a test payment is never sent to Toss with a live key.
-- Additive: a server from before never reads it.
ALTER TABLE payments ADD COLUMN provider_mode TEXT CHECK (provider_mode IN ('test', 'live'));
