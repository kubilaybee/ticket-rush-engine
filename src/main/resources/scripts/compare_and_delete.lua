-- KEYS[1] key, ARGV[1] expected value
-- Returns 1 if the key was deleted, 0 if it is missing or belongs to someone else

if redis.call('GET', KEYS[1]) == ARGV[1] then
  return redis.call('DEL', KEYS[1])
end
return 0
