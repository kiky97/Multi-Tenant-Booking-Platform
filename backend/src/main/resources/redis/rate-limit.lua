-- KEYS[1] counter key, ARGV[1] window ms. INCR and the expiry are set in one step, so a crash
-- between them can no longer leave a counter that never expires (a permanent lockout).
local count = redis.call('INCR', KEYS[1])
if redis.call('PTTL', KEYS[1]) < 0 then
  redis.call('PEXPIRE', KEYS[1], ARGV[1])
end
return count
