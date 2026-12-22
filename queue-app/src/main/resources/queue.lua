-- All keys use one Redis hash tag so ticket, deadline and global/per-popup slot changes are atomic.
local a = cjson.decode(ARGV[1])
local marker = KEYS[1]
local currentGeneration = redis.call('GET', marker)
if a.version == 2 and a.generation == '' then a.generation = currentGeneration end
if not currentGeneration or currentGeneration ~= a.generation then
    return cjson.encode({status=503, code='SERVICE_BUSY', fenced=true})
end
local root = '{popeye-queue}:' .. a.generation .. ':'
local ns, nn = a.nowSec, a.nowNano
local popup = a.popup
local function key(kind, p) return root .. kind .. ':' .. (p or popup) end
local function reached(s, n) return ns > s or (ns == s and nn >= n) end
local function save(t) redis.call('HSET', key('tickets', t.popup), t.id, cjson.encode(t)) end
local function release(t)
    redis.call('SREM', root .. 'active', t.popup .. '|' .. t.id)
    redis.call('SREM', key('active', t.popup), t.id)
    redis.call('ZREM', root .. 'deadlines', t.popup .. '|' .. t.id)
end
local function deadline(t, s, n)
    redis.call('ZADD', root .. 'deadlines', s + n / 1000000000, t.popup .. '|' .. t.id)
end
local function refresh(t)
    if t.entryId and not t.startSec and reached(t.autoSec, t.enterNano) then
        t.startSec, t.startNano = t.autoSec, t.enterNano
        t.expireSec = t.startSec + a.duration
        if t.state == 'ENTERED' then deadline(t, t.expireSec, t.startNano) end
    end
    if t.state == 'CALLED' and reached(t.callSec + a.grace, t.callNano) then
        t.state = 'MISSED'; release(t)
    elseif t.state == 'ENTERED' and t.startSec and reached(t.expireSec, t.startNano) and not t.pending then
        t.state = 'EXPIRED'; release(t)
    end
    save(t)
    return t
end
local function load(id, p)
    if not id then return nil end
    local raw = redis.call('HGET', key('tickets', p), id)
    if raw then return refresh(cjson.decode(raw)) end
end
local function current()
    return load(redis.call('HGET', key('current'), a.member))
end
local function fail(status, code) return cjson.encode({status=status, code=code}) end
local function busy() return fail(503, 'SERVICE_BUSY') end
local function policy(p)
    local meta = redis.call('HMGET', key('meta', p), 'ready', 'visible', 'openSec', 'openNano', 'endSec', 'endNano')
    if meta[1] ~= a.generation or not meta[2] or not meta[3] or not meta[4] or not meta[5] or not meta[6]
            or redis.call('HGET', key('reserved', p), '_ready') ~= a.generation then return nil end
    return meta
end
if a.version == 2 then
    local run = redis.call('GET', root .. 'lease')
    if not run or run ~= string.match(redis.call('INFO', 'server'), 'run_id:(%w+)') then return busy() end
    if a.action == 'issue' or a.action == 'inspect' or a.action == 'enter' or a.action == 'start' or a.action == 'snapshot'
            or a.action == 'verify' or a.action == 'begin' then
        if redis.call('EXISTS', root .. 'catalog') == 0 then return busy() end
        if redis.call('SISMEMBER', root .. 'catalog', popup) == 0 then return fail(404, 'POPUP_NOT_FOUND') end
        local meta = policy(popup)
        if not meta then return busy() end
        a.openSec, a.openNano = tonumber(meta[3]), tonumber(meta[4])
        a.endSec, a.endNano = tonumber(meta[5]), tonumber(meta[6])
        if meta[2] ~= '1' or reached(a.endSec, a.endNano) then return fail(404, 'POPUP_NOT_FOUND') end
        local reservation = redis.call('HGET', key('reserved'), a.member)
        if reservation and a.action == 'begin' then return fail(409, 'ALREADY_RESERVED') end
        if a.action == 'issue' then
            if reservation then return fail(409, 'ALREADY_RESERVED') end
            if not reached(a.openSec, a.openNano) then return fail(403, 'QUEUE_NOT_OPEN') end
            if a.globalCapacity < 1 or a.popupCapacity < 1 or a.batch < 1 then return busy() end
        elseif reservation and (a.action == 'inspect' or a.action == 'enter') then
            return cjson.encode({status=200, code='RESERVATION_CONFIRMED', reservationId=reservation})
        end
    end
end
local function state(t, status)
    local codes = {WAITING='QUEUE_WAITING', CALLED='QUEUE_READY', MISSED='TURN_MISSED',
        ENTERED='ENTRY_GRANTED', EXPIRED='ENTRY_EXPIRED', COMPLETED='RESERVATION_CONFIRMED'}
    return cjson.encode({status=status or 200, code=t and codes[t.state] or 'NOT_QUEUED', ticket=t or cjson.null})
end
local function issueResult(t, status)
    if t.pending then return fail(409, 'ALREADY_ENTERED') end
    if t.state == 'MISSED' then return fail(409, 'TURN_MISSED') end
    if t.state == 'EXPIRED' then return fail(403, 'ENTRY_EXPIRED') end
    if t.state == 'ENTERED' then return fail(409, 'ALREADY_ENTERED') end
    if t.state == 'COMPLETED' then return fail(409, 'ALREADY_RESERVED') end
    return state(t, status)
end
if a.action == 'active' then
    local result = {}
    local source = a.version == 2 and 'pending' or 'active'
    for _, value in ipairs(redis.call('SMEMBERS', root .. source)) do
        local p, id = string.match(value, '^([^|]+)|(.+)$')
        local raw = redis.call('HGET', key('tickets', p), id)
        if raw then
            local t = cjson.decode(raw)
            if t.entryId then
                local entry = {memberId=t.member, popupId=t.popup, ticketId=t.id, entryId=t.entryId}
                if t.pending then
                    entry.generation, entry.claimId, entry.requestKey = a.generation, t.claimId, t.claimKey
                    entry.claimSec, entry.claimNano = t.claimSec, t.claimNano
                end
                table.insert(result, entry)
            end
        end
    end
    return cjson.encode({status=200, code='ACTIVE_ENTRIES', entries=result})
end
if a.action == 'worker' then
    -- Retired generations were reconciled before replacement; retain their history until after popup close.
    for _, old in ipairs(redis.call('ZRANGEBYSCORE', '{popeye-queue}:generations', '-inf', ns)) do
        if old ~= a.generation then
            local previous = '{popeye-queue}:' .. old .. ':'
            for _, p in ipairs(redis.call('ZRANGE', previous .. 'popups', 0, -1)) do
                redis.call('DEL', previous .. 'tickets:' .. p, previous .. 'current:' .. p,
                    previous .. 'waiting:' .. p, previous .. 'meta:' .. p, previous .. 'active:' .. p)
            end
            redis.call('DEL', previous .. 'active', previous .. 'deadlines', previous .. 'popups')
            redis.call('ZREM', '{popeye-queue}:generations', old)
        end
    end
    -- Select a superset by floating-point score; exact second/nanosecond comparison decides expiry.
    local due = redis.call('ZRANGEBYSCORE', root .. 'deadlines', '-inf', ns + 1)
    for _, value in ipairs(due) do
        local p, id = string.match(value, '^([^|]+)|(.+)$')
        local t = load(id, p)
        if not t then redis.call('ZREM', root .. 'deadlines', value) end
    end
    local budget = a.batch
    if a.version == 2 then
        -- One allowance per generation and interval, shared across all queue instances.
        local window = math.floor((ns * 1000 + math.floor(nn / 1000000)) / a.intervalMs)
        local last = tonumber(redis.call('HGET', root .. 'calls', 'window'))
        if last and window < last then return busy() end
        if not last or last < window then
            redis.call('HSET', root .. 'calls', 'window', window, 'remaining', budget)
        else
            budget = tonumber(redis.call('HGET', root .. 'calls', 'remaining')) or 0
        end
    end
    local popups = redis.call('ZRANGE', root .. 'popups', 0, -1)
    for _, p in ipairs(popups) do
        local meta = redis.call('HMGET', key('meta', p), 'openSec', 'openNano', 'endSec', 'endNano')
        local prepared = a.version == 2 and policy(p)
        if meta[1] and meta[3] and (a.version ~= 2 or (prepared and prepared[2] == '1')) then
            local ended = reached(tonumber(meta[3]), tonumber(meta[4]))
            if not ended and reached(tonumber(meta[1]), tonumber(meta[2])) then
                while budget > 0 and redis.call('SCARD', root .. 'active') < a.globalCapacity
                        and redis.call('SCARD', key('active', p)) < a.popupCapacity do
                    local waiting = redis.call('ZRANGE', key('waiting', p), 0, 0)
                    if #waiting == 0 then break end
                    local t = load(waiting[1], p)
                    redis.call('ZREM', key('waiting', p), waiting[1])
                    if t and t.state == 'WAITING' then
                        t.state, t.callSec, t.callNano = 'CALLED', ns, nn
                        redis.call('SADD', root .. 'active', p .. '|' .. t.id)
                        redis.call('SADD', key('active', p), t.id)
                        deadline(t, ns + a.grace, nn)
                        redis.call('HSET', key('meta', p), 'current', t.number)
                        save(t); budget = budget - 1
                    end
                end
            end
            redis.call('HSET', key('meta', p), 'observedSec', ns, 'observedNano', nn)
            if ended and reached(tonumber(meta[3]) + a.retention, tonumber(meta[4]))
                    and redis.call('SCARD', key('active', p)) == 0 then
                redis.call('DEL', key('tickets', p), key('current', p), key('waiting', p), key('meta', p), key('active', p))
                redis.call('ZREM', root .. 'popups', p)
            end
        end
    end
    if a.version == 2 then redis.call('HSET', root .. 'calls', 'remaining', budget) end
    return cjson.encode({status=200, code='WORK_DONE'})
end
if a.action == 'snapshot' then
    if a.version ~= 2 then
        redis.call('HSET', key('meta'), 'openSec', a.openSec, 'openNano', a.openNano, 'endSec', a.endSec, 'endNano', a.endNano)
    end
    redis.call('ZADD', root .. 'popups', a.endSec + a.retention, popup)
    redis.call('ZADD', '{popeye-queue}:generations', 'GT', a.endSec + a.retention, a.generation)
    local values = redis.call('HMGET', key('meta'), 'current', 'observedSec', 'observedNano')
    if not values[2] then
        redis.call('HSET', key('meta'), 'observedSec', ns, 'observedNano', nn)
        values[2], values[3] = tostring(ns), tostring(nn)
    end
    return cjson.encode({status=200, code='QUEUE_STATUS', number=tonumber(values[1]) or 0,
        observedSec=tonumber(values[2]), observedNano=tonumber(values[3])})
end
if a.action == 'complete' then
    if a.version == 2 then
        if not policy(popup) then return busy() end
        redis.call('HSET', key('reserved'), a.member, a.reservationId)
    end
    local t = load(a.ticketId)
    if t and t.member == a.member and (t.entryId == a.entryId or (a.version == 2 and a.entryId == '')) then
        if a.version == 2 then redis.call('SREM', root .. 'pending', popup .. '|' .. t.id) end
        t.pending = nil; t.state = 'COMPLETED'; t.reservationId = a.reservationId
        release(t); save(t)
    end
    return cjson.encode({status=200, code='COMPLETION_RECORDED'})
end
if a.action == 'failClaim' then
    local t = load(a.ticketId)
    if t and t.member == a.member and t.entryId == a.entryId and t.pending and t.claimId == a.claimId then
        if a.version == 2 then redis.call('SREM', root .. 'pending', popup .. '|' .. t.id) end
        t.pending, t.claimKey, t.claimId, t.claimSec, t.claimNano = nil, nil, nil, nil, nil
        refresh(t)
    end
    return cjson.encode({status=200, code='FAILURE_RECORDED'})
end
local t = current()
if a.action == 'inspect' then return state(t) end
if a.action == 'issue' then
    if a.pointer and a.pointer ~= '' then
        local previous = load(a.pointer)
        if not previous or previous.member ~= a.member then return fail(409, 'QUEUE_TICKET_CHANGED') end
        if previous.successor then
            if not t or t.id ~= previous.successor then return fail(409, 'QUEUE_TICKET_CHANGED') end
            return issueResult(t, 200)
        end
        if not t or previous.id ~= t.id then return fail(409, 'QUEUE_TICKET_CHANGED') end
        if t.pending then return fail(409, 'ALREADY_ENTERED') end
        if t.state ~= 'MISSED' and t.state ~= 'EXPIRED' then return fail(409, 'QUEUE_TICKET_CHANGED') end
        previous.successor = a.newTicketId; save(previous)
    elseif t then
        return issueResult(t, 200)
    end
    local number = redis.call('HINCRBY', key('meta'), 'next', 1)
    t = {id=a.newTicketId, popup=popup, member=a.member, number=number, issueSec=ns, issueNano=nn, state='WAITING'}
    save(t)
    redis.call('HSET', key('current'), a.member, t.id)
    redis.call('ZADD', key('waiting'), number, t.id)
    if a.version ~= 2 then
        redis.call('HSET', key('meta'), 'openSec', a.openSec, 'openNano', a.openNano, 'endSec', a.endSec, 'endNano', a.endNano)
    end
    redis.call('ZADD', root .. 'popups', a.endSec + a.retention, popup)
    redis.call('ZADD', '{popeye-queue}:generations', 'GT', a.endSec + a.retention, a.generation)
    return state(t, 201)
end
if a.action == 'enter' then
    local submitted = load(a.ticketId)
    if not submitted or submitted.member ~= a.member then return fail(403, 'NO_TICKET') end
    if not t then return fail(403, 'NO_TICKET') end
    if t.id ~= a.ticketId then return fail(409, 'QUEUE_TICKET_CHANGED') end
    if t.state == 'MISSED' then return fail(409, 'TURN_MISSED') end
    if t.state == 'EXPIRED' then return fail(403, 'ENTRY_EXPIRED') end
    if t.state == 'WAITING' then return fail(403, 'NOT_YOUR_TURN') end
    if not t.entryId then
        t.entryId, t.token = a.newEntryId, a.newEntryToken
        t.enterSec, t.enterNano, t.autoSec, t.state = ns, nn, ns + a.autoDelay, 'ENTERED'
        deadline(t, t.autoSec + a.duration, nn); save(t)
    end
    return cjson.encode({status=200, code='ENTRY_GRANTED', ticket=t})
end
if a.action == 'verify' or a.action == 'start' or a.action == 'begin' then
    if not t or not t.entryId or t.token ~= a.token then return fail(403, 'NOT_ENTERED') end
    if a.action == 'begin' and t.claimKey == a.requestKey then
        return cjson.encode({status=200, code='CLAIM_ACCEPTED', generation=a.generation, ticket=t})
    end
    if t.state == 'EXPIRED' then return fail(403, 'ENTRY_EXPIRED') end
    if a.action == 'verify' then
        if t.state ~= 'ENTERED' then return fail(403, 'NOT_ENTERED') end
        if t.expireSec and reached(t.expireSec, t.startNano) then return fail(403, 'ENTRY_EXPIRED') end
        return cjson.encode({status=200, code='ENTRY_VERIFIED', ticket=t})
    end
    if a.action == 'start' then
        if not t.startSec then
            t.startSec, t.startNano, t.expireSec = ns, nn, ns + a.duration
            deadline(t, t.expireSec, nn); save(t)
        end
        return cjson.encode({status=200, code='ENTRY_STARTED', ticket=t})
    end
    if t.state == 'COMPLETED' then return fail(409, 'ALREADY_RESERVED') end
    if not t.startSec then return fail(409, 'ENTRY_NOT_STARTED') end
    if t.pending then return fail(409, 'REQUEST_IN_PROGRESS') end
    if reached(t.expireSec, t.startNano) then return fail(403, 'ENTRY_EXPIRED') end
    t.pending, t.claimKey, t.claimId = true, a.requestKey, a.claimId
    t.claimSec, t.claimNano = ns, nn
    if a.version == 2 then redis.call('SADD', root .. 'pending', popup .. '|' .. t.id) end
    save(t)
    return cjson.encode({status=200, code='CLAIM_ACCEPTED', generation=a.generation, ticket=t})
end
return fail(503, 'SERVICE_BUSY')
