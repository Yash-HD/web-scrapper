-- Deletes a lease, but only if the caller still owns it.
-- KEYS: lease   ARGV: owner token
if redis.call('GET', KEYS[1]) == ARGV[1] then
  return redis.call('DEL', KEYS[1])
end
return 0
