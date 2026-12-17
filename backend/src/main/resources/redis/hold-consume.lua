-- KEYS[1] token key, KEYS[2] staff hold hash
-- ARGV[1] token, ARGV[2] expected token value (slot details + owner)
-- Burns the hold only if it still exists and was issued for exactly this slot and caller. A
-- mismatch leaves it untouched so the rightful holder can still confirm it.
local value = redis.call('GET', KEYS[1])
if not value or value ~= ARGV[2] then
  return 0
end
redis.call('HDEL', KEYS[2], ARGV[1])
redis.call('DEL', KEYS[1])
return 1
