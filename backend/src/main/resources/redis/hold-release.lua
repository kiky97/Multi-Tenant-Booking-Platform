-- KEYS[1] token key, KEYS[2] staff hold hash
-- ARGV[1] token, ARGV[2] token value read just before (must be unchanged)
local value = redis.call('GET', KEYS[1])
if not value or value ~= ARGV[2] then
  return 0
end
redis.call('HDEL', KEYS[2], ARGV[1])
redis.call('DEL', KEYS[1])
return 1
