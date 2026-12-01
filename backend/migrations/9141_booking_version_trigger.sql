-- Every write that changes who does a booking, its state or its slot counts as an edit (version, 9073), whichever code
-- path wrote it: the assignment board's version check then also catches customer reschedules, staff status changes,
-- no-show reassignment and partner job moves made after the board was loaded.
CREATE FUNCTION bookings_bump_version() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    NEW.version := OLD.version + 1;
    RETURN NEW;
END
$$;
CREATE TRIGGER bookings_version BEFORE UPDATE ON bookings
    FOR EACH ROW
    WHEN (OLD.pro_id IS DISTINCT FROM NEW.pro_id OR OLD.status IS DISTINCT FROM NEW.status
          OR OLD.visit_date IS DISTINCT FROM NEW.visit_date OR OLD.start_hour IS DISTINCT FROM NEW.start_hour)
    EXECUTE FUNCTION bookings_bump_version();
