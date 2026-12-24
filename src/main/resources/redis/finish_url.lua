-- Records the outcome of a URL exactly once and completes the crawl when nothing is pending.
-- KEYS: done, pending, reserved, stats, workers, recent, config, index version
-- ARGV: url hash, outcome, worker id, recent page JSON, now (ISO), recent limit, ttl seconds
if redis.call('SADD', KEYS[1], ARGV[1]) == 1 then
  if ARGV[2] == 'INDEXED' then
    redis.call('INCR', KEYS[8])
    redis.call('HINCRBY', KEYS[4], 'indexed', 1)
    redis.call('HINCRBY', KEYS[5], ARGV[3], 1)
    redis.call('LPUSH', KEYS[6], ARGV[4])
    redis.call('LTRIM', KEYS[6], 0, tonumber(ARGV[6]) - 1)
  else
    redis.call('SREM', KEYS[3], ARGV[1])
    if ARGV[2] == 'FAILED' then
      redis.call('HINCRBY', KEYS[4], 'failed', 1)
    elseif ARGV[2] == 'BLOCKED' then
      redis.call('HINCRBY', KEYS[4], 'blocked', 1)
    end
  end
end
redis.call('SREM', KEYS[2], ARGV[1])
if redis.call('SCARD', KEYS[2]) == 0 and redis.call('HGET', KEYS[4], 'state') == 'RUNNING' then
  redis.call('HSET', KEYS[4], 'state', 'COMPLETED', 'finishedAt', ARGV[5])
end
-- The index version belongs to no crawl and never expires
for i = 1, #KEYS - 1 do
  redis.call('EXPIRE', KEYS[i], ARGV[7])
end
return 1
