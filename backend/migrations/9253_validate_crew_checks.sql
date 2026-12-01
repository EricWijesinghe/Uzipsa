-- M3.5: validates the CHECKs 9250 added NOT VALID. Its own transaction: VALIDATE takes only SHARE UPDATE EXCLUSIVE,
-- so chat reads and writes go on during the scan.
ALTER TABLE chat_threads VALIDATE CONSTRAINT chat_threads_audience_check;
ALTER TABLE chat_threads VALIDATE CONSTRAINT chat_threads_check;
ALTER TABLE chat_messages VALIDATE CONSTRAINT chat_messages_sender_check;
