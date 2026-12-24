-- Claims a URL for one worker. Returns DONE, BUSY or CLAIMED.
-- KEYS: done set, lease   ARGV: url hash, owner token, lease ms
if redis.call('SISMEMBER', KEYS[1], ARGV[1]) == 1 then
  return 'DONE'
end
if redis.call('SET', KEYS[2], ARGV[2], 'NX', 'PX', ARGV[3]) then
  return 'CLAIMED'
end
return 'BUSY'
