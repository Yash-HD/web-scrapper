-- Reserves one of the crawl's maxPages slots. Returns 1 if the URL holds a slot.
-- Reserving is per URL, so a redelivered URL reuses the slot it already has.
-- KEYS: reserved set   ARGV: url hash, max pages
if redis.call('SISMEMBER', KEYS[1], ARGV[1]) == 1 then
  return 1
end
if redis.call('SCARD', KEYS[1]) >= tonumber(ARGV[2]) then
  return 0
end
redis.call('SADD', KEYS[1], ARGV[1])
return 1
