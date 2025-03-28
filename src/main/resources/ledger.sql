CREATE TABLE IF NOT EXISTS wallet (
 owner_id text NOT NULL, currency text NOT NULL CHECK(currency IN ('USD','EUR')),
 opening bigint NOT NULL CHECK(opening>=0),
 book bigint NOT NULL, reserved bigint NOT NULL DEFAULT 0 CHECK(reserved BETWEEN 0 AND book),
 PRIMARY KEY(owner_id,currency)
);
INSERT INTO wallet(owner_id,currency,opening,book)
 SELECT x,c,100000,100000 FROM unnest(array['Atlas','Birch','Cedar']) x
 CROSS JOIN unnest(array['USD','EUR']) c ON CONFLICT DO NOTHING;

CREATE TABLE IF NOT EXISTS head (
 singleton boolean PRIMARY KEY CHECK(singleton), seq bigint NOT NULL, digest text NOT NULL
);
INSERT INTO head VALUES(true,0,'genesis') ON CONFLICT DO NOTHING;
CREATE TABLE IF NOT EXISTS journal (
 seq bigint PRIMARY KEY, request uuid UNIQUE NOT NULL,
 kind text NOT NULL CHECK(kind IN ('TRANSFER','HOLD','CAPTURE','RELEASE')),
 src text NOT NULL, dst text NOT NULL CHECK(dst<>src), currency text NOT NULL,
 units bigint NOT NULL CHECK(units BETWEEN 1 AND 1000000000),
 ref uuid UNIQUE REFERENCES journal(request),
 CHECK((ref IS NOT NULL)=(kind IN ('CAPTURE','RELEASE'))),
 FOREIGN KEY(src,currency) REFERENCES wallet(owner_id,currency),
 FOREIGN KEY(dst,currency) REFERENCES wallet(owner_id,currency),
 digest text NOT NULL
);
CREATE OR REPLACE VIEW legs AS
 SELECT seq,currency,src AS account,-units AS delta FROM journal WHERE kind IN ('TRANSFER','CAPTURE')
 UNION ALL
 SELECT seq,currency,dst,units FROM journal WHERE kind IN ('TRANSFER','CAPTURE');

CREATE OR REPLACE FUNCTION chain_link(previous text, item journal) RETURNS text
 LANGUAGE sql IMMUTABLE AS $$
 SELECT encode(sha256(convert_to(jsonb_build_array(previous,item.seq,item.request,item.kind,
 item.src,item.dst,item.currency,item.units,item.ref)::text,'UTF8')),'hex')
$$;
CREATE OR REPLACE FUNCTION append_item() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE tip head;
BEGIN
 SELECT * INTO STRICT tip FROM head WHERE singleton FOR UPDATE;
 IF NEW.ref IS NOT NULL AND NOT EXISTS (
   SELECT 1 FROM journal WHERE request=NEW.ref AND kind='HOLD' AND
   (src,dst,currency,units)=(NEW.src,NEW.dst,NEW.currency,NEW.units)
 ) THEN RAISE EXCEPTION 'invalid reservation' USING ERRCODE='23514'; END IF;
 NEW.seq:=tip.seq+1;
 NEW.digest:=chain_link(tip.digest,NEW);
 RETURN NEW;
END $$;
CREATE OR REPLACE FUNCTION apply_item() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 UPDATE wallet SET
  reserved=reserved+CASE NEW.kind WHEN 'HOLD' THEN NEW.units WHEN 'TRANSFER' THEN 0 ELSE -NEW.units END,
  book=book-CASE WHEN NEW.kind IN ('TRANSFER','CAPTURE') THEN NEW.units ELSE 0 END
 WHERE owner_id=NEW.src AND currency=NEW.currency;
 IF NEW.kind IN ('TRANSFER','CAPTURE') THEN
  UPDATE wallet SET book=book+NEW.units WHERE owner_id=NEW.dst AND currency=NEW.currency;
 END IF;
 UPDATE head SET seq=NEW.seq,digest=NEW.digest WHERE singleton AND seq=NEW.seq-1;
 IF NOT FOUND THEN RAISE EXCEPTION 'journal position conflict'; END IF;
 RETURN NULL;
END $$;
CREATE OR REPLACE FUNCTION immutable_item() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'append only' USING ERRCODE='23514'; END $$;
CREATE OR REPLACE TRIGGER assign_seq BEFORE INSERT ON journal FOR EACH ROW EXECUTE FUNCTION append_item();
CREATE OR REPLACE TRIGGER apply_leg AFTER INSERT ON journal FOR EACH ROW EXECUTE FUNCTION apply_item();
CREATE OR REPLACE TRIGGER prevent_mutation BEFORE UPDATE OR DELETE ON journal FOR EACH ROW EXECUTE FUNCTION immutable_item();

-- Lock the head first. A separate query inside this VOLATILE function observes a
-- duplicate that committed while waiting under PostgreSQL READ COMMITTED.
-- All successful journal positions are positive. Negative values are non-posting outcomes.
CREATE OR REPLACE FUNCTION post_instruction(
 p_request uuid,p_kind text,p_src text,p_dst text,p_currency text,p_units bigint,p_ref uuid,p_expected bigint
) RETURNS bigint LANGUAGE plpgsql VOLATILE AS $$
DECLARE
 tip head;
 prior journal;
 result bigint;
BEGIN
 SELECT * INTO tip FROM head WHERE singleton FOR UPDATE;
 IF NOT FOUND OR tip.seq<0 THEN RETURN -3; END IF;
 SELECT * INTO prior FROM journal WHERE request=p_request;
 IF FOUND THEN
   IF (prior.kind,prior.src,prior.dst,prior.currency,prior.units,prior.ref)
      IS DISTINCT FROM (p_kind,p_src,p_dst,p_currency,p_units,p_ref) THEN RETURN -1; END IF;
   RETURN prior.seq;
 END IF;
 IF p_expected IS NOT NULL AND p_expected<>tip.seq THEN RETURN -2; END IF;
 IF tip.seq=0 THEN
   IF tip.digest<>'genesis' OR EXISTS(SELECT FROM journal) THEN RETURN -3; END IF;
 ELSIF NOT EXISTS(SELECT FROM journal WHERE seq=tip.seq AND digest=tip.digest)
    OR EXISTS(SELECT FROM journal WHERE seq>tip.seq) THEN RETURN -3;
 END IF;
 INSERT INTO journal(request,kind,src,dst,currency,units,ref)
 VALUES(p_request,p_kind,p_src,p_dst,p_currency,p_units,p_ref) RETURNING seq INTO result;
 RETURN result;
END $$;

CREATE OR REPLACE FUNCTION balances(at_seq bigint)
 RETURNS TABLE(account text, code text, posted numeric, held numeric) LANGUAGE sql STABLE AS $$
 -- A hold contributes a positive reservation. Its unique capture or release
 -- cancels it only when that closing event is inside the historical prefix.
 WITH totals AS (
   SELECT e.account_id,j.currency,sum(e.movement) net,sum(e.reservation) pending
   FROM journal j CROSS JOIN LATERAL (
     VALUES (j.src,CASE WHEN j.kind IN ('TRANSFER','CAPTURE') THEN -j.units ELSE 0 END,
                   CASE j.kind WHEN 'HOLD' THEN j.units WHEN 'TRANSFER' THEN 0 ELSE -j.units END),
            (j.dst,CASE WHEN j.kind IN ('TRANSFER','CAPTURE') THEN j.units ELSE 0 END,0)
   ) e(account_id,movement,reservation)
   WHERE j.seq<=at_seq GROUP BY e.account_id,j.currency
 )
 SELECT w.owner_id,w.currency,w.opening+coalesce(t.net,0),coalesce(t.pending,0)
 FROM wallet w LEFT JOIN totals t ON (t.account_id,t.currency)=(w.owner_id,w.currency)
$$;
CREATE OR REPLACE VIEW integrity AS
 WITH links AS (SELECT j.seq,j.digest,chain_link(lag(j.digest,1,'genesis') OVER (ORDER BY j.seq),j) expected FROM journal j)
 SELECT (SELECT count(*) FROM links WHERE expected<>digest)=0
 AND (SELECT count(*) FROM wallet)=6
 AND NOT EXISTS(SELECT FROM wallet WHERE owner_id NOT IN ('Atlas','Birch','Cedar') OR opening<>100000)
 AND NOT EXISTS(SELECT FROM journal WHERE seq<1)
 AND NOT EXISTS(
   SELECT FROM journal j LEFT JOIN journal h ON h.request=j.ref
   WHERE j.ref IS NOT NULL AND (h.seq IS NULL OR h.seq>=j.seq OR h.kind<>'HOLD' OR
     (j.src,j.dst,j.currency,j.units)<>(h.src,h.dst,h.currency,h.units)))
 AND seq=(SELECT count(*) FROM journal)
 AND seq=coalesce((SELECT max(seq) FROM journal),0)
 AND digest=coalesce((SELECT digest FROM journal ORDER BY seq DESC LIMIT 1),'genesis')
 AND NOT EXISTS(SELECT FROM balances(seq) b JOIN wallet w ON (w.owner_id,w.currency)=(b.account,b.code)
 WHERE (book,reserved)<>(posted,held)) AS valid FROM head;
