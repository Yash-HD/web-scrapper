-- Adds URLs to the pending set and returns the 1-based positions of those to publish.
-- KEYS: pending set, done set   ARGV: '1' to republish pending URLs, then url hashes
local publish = {}
for i = 2, #ARGV do
  if redis.call('SISMEMBER', KEYS[2], ARGV[i]) == 0 then
    local added = redis.call('SADD', KEYS[1], ARGV[i])
    if added == 1 or ARGV[1] == '1' then
      publish[#publish + 1] = i - 1
    end
  end
end
return publish
