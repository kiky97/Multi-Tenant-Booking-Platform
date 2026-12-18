import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

function textResponse(body, status, contentType = 'text/plain') {
    return new Response(body, {
        status,
        headers: {
            'Content-Type': contentType
        }
    });
}

function jsonResponse(body, status = 200) {
    return textResponse(JSON.stringify(body), status, 'application/json');
}

async function loadApi() {
    vi.resetModules();
    vi.stubEnv('VITE_PUBLIC_ORGANIZATION_ID', 'org-1');
    return import('../api/publicApi');
}

function routeFetch(routes) {
    fetch.mockImplementation((url, options = {}) => {
        const path = new URL(url).pathname;
        const method = options.method || 'GET';
        const handler = routes[`${method} ${path}`];
        if (!handler) {
            return Promise.resolve(jsonResponse({ message: `unexpected ${method} ${path}` }, 404));
        }
        return Promise.resolve(handler(url, options));
    });
}

describe('publicApi public error masking', () => {
    let api;

    beforeEach(async () => {
        vi.stubGlobal('fetch', vi.fn());
        window.localStorage.clear();
        api = await loadApi();
    });

    afterEach(() => {
        vi.unstubAllGlobals();
        vi.unstubAllEnvs();
    });

    it('masks network failures as the public outage message', async () => {
        fetch.mockRejectedValueOnce(new TypeError('Failed to fetch'));

        await expect(api.publicApi.getTreatments()).rejects.toMatchObject({
            message: api.PUBLIC_FEATURE_UNAVAILABLE_MESSAGE,
            status: 0,
            isFeatureUnavailable: true
        });
    });

    it('masks Spring plain-text CORS failures as the public outage message', async () => {
        fetch.mockResolvedValueOnce(textResponse('Invalid CORS request', 403));

        await expect(api.publicApi.getTreatments()).rejects.toMatchObject({
            message: api.PUBLIC_FEATURE_UNAVAILABLE_MESSAGE,
            status: 403,
            payload: 'Invalid CORS request',
            isFeatureUnavailable: true
        });
    });

    it('keeps actionable messages visible', async () => {
        const message = 'An account with this email already exists';
        fetch.mockResolvedValueOnce(jsonResponse({ message }, 409));

        const error = await api.publicApi
            .registerCustomer({ name: 'A', email: 'a@b.io', password: 'x' })
            .catch((caught) => caught);

        expect(error.message).toBe(message);
        expect(api.isPublicFeatureUnavailableError(error)).toBe(false);
    });
});

describe('publicApi multi-tenant booking adapter', () => {
    let api;

    beforeEach(async () => {
        vi.stubGlobal('fetch', vi.fn());
        window.localStorage.clear();
        api = await loadApi();
    });

    afterEach(() => {
        vi.unstubAllGlobals();
        vi.unstubAllEnvs();
    });

    it('maps staff and services to the shapes the site expects', async () => {
        routeFetch({
            'GET /api/v1/public/organizations/org-1/staff': () => jsonResponse([{ id: 's1', name: 'Ann' }]),
            'GET /api/v1/public/organizations/org-1/services': () =>
                jsonResponse([{ id: 'v1', name: 'Cut', durationMinutes: 30, price: 25 }])
        });

        const [employee] = await api.publicApi.getEmployees();
        const [treatment] = await api.publicApi.getTreatments();

        expect(employee).toMatchObject({ id: 's1', name: 'Ann', bookable: true, treatmentIds: ['v1'] });
        expect(treatment).toMatchObject({ id: 'v1', name: 'Cut', durationMinutes: 30, price: 25 });
    });

    it('runs sign-in, hold, booking and status polling against the new API', async () => {
        const calls = [];
        routeFetch({
            'GET /api/v1/public/organizations/org-1': () =>
                jsonResponse({ id: 'org-1', name: 'Salon', timezone: 'Europe/Dublin' }),
            'GET /api/v1/public/organizations/org-1/slots': () =>
                jsonResponse([{ startTime: '2026-07-01T09:00:00Z', endTime: '2026-07-01T09:30:00Z' }]),
            'POST /api/v1/customers': () => jsonResponse({ id: 'c1' }),
            'POST /api/v1/auth/login': () => jsonResponse({ accessToken: 'jwt-1', role: 'CUSTOMER' }),
            'POST /api/v1/booking-holds': (url, options) => {
                calls.push(['hold', JSON.parse(options.body), options.headers]);
                return jsonResponse({ holdToken: 'hold-1', expiresAt: '2026-07-01T08:05:00Z' });
            },
            'POST /api/v1/organizations/org-1/bookings': (url, options) => {
                calls.push(['book', JSON.parse(options.body), options.headers]);
                return jsonResponse({ id: 'b1', status: 'HELD', clientSecret: 'pi_123_secret_abc' });
            },
            'GET /api/v1/my-bookings/b1': () => jsonResponse({ id: 'b1', status: 'CONFIRMED' })
        });

        // Dublin is UTC+1 in July: 09:00Z is shown as 10:00 local.
        const [slot] = await api.publicApi.getAvailability({ employeeId: 's1', treatmentId: 'v1', date: '2026-07-01' });
        expect(slot).toMatchObject({ startTime: '10:00:00', endTime: '10:30:00', available: true });

        await api.publicApi.registerCustomer({ name: 'Ann', email: 'a@b.io', password: 'pw' });
        expect(api.getCustomerToken()).toBe('jwt-1');

        const hold = await api.publicApi.holdBookingSlot({
            employeeId: 's1',
            treatmentId: 'v1',
            bookingDate: '2026-07-01',
            startTime: slot.startTime,
            endTime: slot.endTime
        });
        expect(hold).toMatchObject({ id: 'hold-1', holdAccessToken: 'hold-1' });

        const session = await api.publicApi.prepareHeldBookingCheckout('hold-1', {
            customer: { name: 'Ann', email: 'a@b.io' },
            confirmationTokenId: 'ctoken_1'
        });
        expect(session).toMatchObject({
            paymentIntentId: 'pi_123',
            clientSecret: 'pi_123_secret_abc',
            paymentStatus: 'requires_confirmation',
            confirmationTokenId: 'ctoken_1'
        });

        const booking = await api.publicApi.confirmHeldBooking('hold-1', { paymentIntentId: 'pi_123' });
        expect(booking).toMatchObject({ id: 'b1', status: 'PENDING', startTime: '10:00:00', customerName: 'Ann' });
        expect(await api.publicApi.getBooking('b1')).toMatchObject({ id: 'b1', status: 'CONFIRMED' });

        expect(calls[0][1]).toEqual({
            organizationId: 'org-1',
            staffId: 's1',
            serviceId: 'v1',
            startTime: '2026-07-01T09:00:00Z'
        });
        expect(calls[1][1]).toEqual({
            staffId: 's1',
            serviceId: 'v1',
            startTime: '2026-07-01T09:00:00Z',
            holdToken: 'hold-1'
        });
        for (const [, , headers] of calls) {
            expect(headers).toMatchObject({ Authorization: 'Bearer jwt-1' });
        }
    });

    it('explains a taken slot instead of showing a bare status', async () => {
        routeFetch({
            'GET /api/v1/public/organizations/org-1': () => jsonResponse({ id: 'org-1', name: 'S', timezone: 'UTC' }),
            'GET /api/v1/public/organizations/org-1/slots': () =>
                jsonResponse([{ startTime: '2026-07-01T09:00:00Z', endTime: '2026-07-01T09:30:00Z' }]),
            'POST /api/v1/booking-holds': () => jsonResponse({ error: 'Conflict' }, 409)
        });
        const [slot] = await api.publicApi.getAvailability({ employeeId: 's1', treatmentId: 'v1', date: '2026-07-01' });

        await expect(api.publicApi.holdBookingSlot({
            employeeId: 's1',
            treatmentId: 'v1',
            bookingDate: '2026-07-01',
            startTime: slot.startTime,
            endTime: slot.endTime
        })).rejects.toMatchObject({ status: 409, message: expect.stringMatching(/just been taken/) });
    });

    it('rejects a non-customer login', async () => {
        routeFetch({
            'POST /api/v1/auth/login': () => jsonResponse({ accessToken: 'jwt-p', role: 'PROVIDER' })
        });

        await expect(api.publicApi.loginCustomer({ email: 'p@b.io', password: 'pw' })).rejects.toMatchObject({
            status: 403
        });
        expect(api.getCustomerToken()).toBeNull();
    });
});
