-- KEYS[1] staff hold hash, KEYS[2] token key
-- ARGV[1] token, ARGV[2] start ms, ARGV[3] end ms, ARGV[4] now ms, ARGV[5] ttl ms, ARGV[6] token value
-- Atomically rejects any active hold whose [start, end) overlaps the requested window, not just an
-- identical one, then records the new hold.
local now = tonumber(ARGV[4])
local startMs = tonumber(ARGV[2])
local endMs = tonumber(ARGV[3])
local entries = redis.call('HGETALL', KEYS[1])
for i = 1, #entries, 2 do
  local s, e, exp = string.match(entries[i + 1], '^(%d+):(%d+):(%d+)$')
  if exp == nil or tonumber(exp) <= now then
    redis.call('HDEL', KEYS[1], entries[i])
  elseif tonumber(s) < endMs and tonumber(e) > startMs then
    return 0
  end
end
redis.call('HSET', KEYS[1], ARGV[1], ARGV[2] .. ':' .. ARGV[3] .. ':' .. (now + tonumber(ARGV[5])))
redis.call('PEXPIRE', KEYS[1], ARGV[5])
redis.call('SET', KEYS[2], ARGV[6], 'PX', ARGV[5])
return 1
