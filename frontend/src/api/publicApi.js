import { extractFriendlyErrorMessage } from '../utils/appErrorBus';

const API_BASE_URL = (import.meta.env.VITE_API_BASE_URL || '').replace(/\/$/, '');
// The public site belongs to one organization of the multi-tenant backend.
const ORGANIZATION_ID = (import.meta.env.VITE_PUBLIC_ORGANIZATION_ID || '').trim();
const CUSTOMER_TOKEN_STORAGE_KEY = 'customerAccessToken';
export const PUBLIC_FEATURE_UNAVAILABLE_MESSAGE =
    'Out of Service. Please contact the administration for assistance.';

const TECHNICAL_PUBLIC_ERROR_PATTERNS = [
    /invalid cors request/i,
    /cors policy/i,
    /access-control-allow-origin/i,
    /failed to fetch/i,
    /load failed/i,
    /networkerror/i,
    /unexpected error occurred/i,
    /whitelabel error page/i
];

function buildRequestUrl(path, params) {
    const url = new URL(`${API_BASE_URL}${path}`, window.location.origin);

    if (params) {
        Object.entries(params).forEach(([key, value]) => {
            if (value !== undefined && value !== null && value !== '') {
                url.searchParams.set(key, value);
            }
        });
    }

    return url;
}

export class PublicApiError extends Error {
    constructor(message, status, payload, options = {}) {
        super(message);
        this.name = 'PublicApiError';
        this.status = status;
        this.payload = payload;
        this.fieldErrors = payload?.fieldErrors || {};
        this.isFeatureUnavailable = Boolean(options.isFeatureUnavailable);

        if (options.cause) {
            this.cause = options.cause;
        }
    }
}

function getPayloadText(payload) {
    if (!payload) {
        return '';
    }

    if (typeof payload === 'string') {
        return payload;
    }

    if (typeof payload === 'object') {
        return [payload.message, payload.error, payload.path]
            .filter(Boolean)
            .join(' ');
    }

    return String(payload);
}

function isTechnicalPublicFailure(status, payload, message = '') {
    if (status === 0 || (typeof status === 'number' && status >= 500)) {
        return true;
    }

    const searchableText = `${message} ${getPayloadText(payload)}`.trim();

    if (!searchableText) {
        return false;
    }

    if (TECHNICAL_PUBLIC_ERROR_PATTERNS.some((pattern) => pattern.test(searchableText))) {
        return true;
    }

    return status === 403 && /\bforbidden\b/i.test(searchableText);
}

export function isPublicFeatureUnavailableError(error) {
    return Boolean(
        error?.isFeatureUnavailable ||
        isTechnicalPublicFailure(error?.status ?? error?.response?.status, error?.payload, error?.message)
    );
}

async function request(path, options = {}) {
    const { params, headers, body, ...rest } = options;
    const url = buildRequestUrl(path, params);

    let response;

    try {
        response = await fetch(url.toString(), {
            ...rest,
            headers: {
                Accept: 'application/json',
                ...(body ? { 'Content-Type': 'application/json' } : {}),
                ...headers
            },
            body
        });
    } catch (error) {
        throw new PublicApiError(
            PUBLIC_FEATURE_UNAVAILABLE_MESSAGE,
            0,
            null,
            {
                cause: error,
                isFeatureUnavailable: true
            }
        );
    }

    const isJson = response.headers.get('content-type')?.includes('application/json');
    const payload = isJson
        ? await response.json().catch(() => null)
        : await response.text().catch(() => '');

    if (!response.ok) {
        const message = extractFriendlyErrorMessage(
            {
                message: payload?.message || (typeof payload === 'string' ? payload : ''),
                payload,
                response: {
                    data: payload,
                    status: response.status
                },
                status: response.status
            },
            `Request failed with status ${response.status}`
        );

        const isFeatureUnavailable = isTechnicalPublicFailure(response.status, payload, message);

        throw new PublicApiError(
            isFeatureUnavailable ? PUBLIC_FEATURE_UNAVAILABLE_MESSAGE : message,
            response.status,
            payload,
            { isFeatureUnavailable }
        );
    }

    return payload;
}

// ---- customer session (kept apart from the /console staff session) ----

export function getCustomerToken() {
    try {
        return window.localStorage.getItem(CUSTOMER_TOKEN_STORAGE_KEY);
    } catch {
        return null;
    }
}

function saveCustomerToken(token) {
    try {
        window.localStorage.setItem(CUSTOMER_TOKEN_STORAGE_KEY, token);
    } catch {
        // Storage can be unavailable (private mode); the session then lasts for this page only.
    }
}

export function clearCustomerSession() {
    try {
        window.localStorage.removeItem(CUSTOMER_TOKEN_STORAGE_KEY);
    } catch {
        // ignore
    }
}

function authHeaders() {
    const token = getCustomerToken();
    return token ? { Authorization: `Bearer ${token}` } : undefined;
}

function organizationPath(suffix = '') {
    if (!ORGANIZATION_ID) {
        throw new PublicApiError(PUBLIC_FEATURE_UNAVAILABLE_MESSAGE, 0, null, {
            isFeatureUnavailable: true
        });
    }
    return `/api/v1/public/organizations/${ORGANIZATION_ID}${suffix}`;
}

// ---- organization-local time helpers ----

let organizationPromise = null;

function loadOrganization() {
    if (!organizationPromise) {
        organizationPromise = request(organizationPath()).catch((error) => {
            organizationPromise = null;
            throw error;
        });
    }
    return organizationPromise;
}

function localTimeParts(instant, timeZone) {
    const parts = new Intl.DateTimeFormat('en-GB', {
        timeZone,
        year: 'numeric',
        month: '2-digit',
        day: '2-digit',
        hour: '2-digit',
        minute: '2-digit',
        second: '2-digit',
        hourCycle: 'h23'
    }).formatToParts(new Date(instant));
    const value = (type) => parts.find((part) => part.type === type)?.value;
    return {
        date: `${value('year')}-${value('month')}-${value('day')}`,
        time: `${value('hour')}:${value('minute')}:${value('second')}`
    };
}

// The booking page works in organization-local "YYYY-MM-DD" + "HH:MM:SS"; the API works in
// instants. Remember which instant each listed slot stands for, so a hold uses the exact value.
const slotInstants = new Map();
const holdContexts = new Map();
const bookingContexts = new Map();

function slotKey(staffId, date, startTime) {
    return `${staffId}|${date}|${startTime}`;
}

const SLOT_TAKEN_MESSAGE = 'This time has just been taken. Please choose another time.';

// The API's error bodies carry no user-facing text, so give conflicts a clear message.
async function withSlotConflictMessage(promise) {
    try {
        return await promise;
    } catch (error) {
        if (error instanceof PublicApiError && error.status === 409) {
            throw new PublicApiError(SLOT_TAKEN_MESSAGE, 409, error.payload);
        }
        throw error;
    }
}

function toBookingResult(booking, context) {
    return {
        id: booking.id,
        // The payment webhook moves a booking from HELD to CONFIRMED; the page calls that PENDING.
        status: booking.status === 'HELD' ? 'PENDING' : booking.status,
        bookingDate: context?.bookingDate,
        startTime: context?.startTime,
        endTime: context?.endTime,
        customerName: context?.customer?.name,
        customerEmail: context?.customer?.email
    };
}

export const publicApi = {
    getHairSalon: () => loadOrganization(),

    getTreatments: async () => {
        const services = await request(organizationPath('/services'));
        return services.map((service, index) => ({
            id: service.id,
            name: service.name,
            durationMinutes: service.durationMinutes,
            price: service.price,
            description: '',
            photoUrl: null,
            displayOrder: index
        }));
    },

    // Every staff member can perform every service: the backend has no per-staff service list.
    getEmployees: async () => {
        const [staff, services] = await Promise.all([
            request(organizationPath('/staff')),
            request(organizationPath('/services'))
        ]);
        const serviceIds = services.map((service) => service.id);
        return staff.map((member, index) => ({
            id: member.id,
            name: member.name,
            role: '',
            bio: '',
            photoUrl: null,
            bookable: true,
            treatmentIds: serviceIds,
            displayOrder: index
        }));
    },

    getBookingCheckoutConfig: () => request('/api/v1/stripe/checkout-config'),

    getAvailability: async ({ employeeId, date, treatmentId }) => {
        const [organization, slots] = await Promise.all([
            loadOrganization(),
            request(organizationPath('/slots'), {
                params: { staffId: employeeId, serviceId: treatmentId, date }
            })
        ]);
        return slots.map((slot) => {
            const start = localTimeParts(slot.startTime, organization.timezone);
            const end = localTimeParts(slot.endTime, organization.timezone);
            slotInstants.set(slotKey(employeeId, date, start.time), slot.startTime);
            return {
                startTime: start.time,
                endTime: end.time,
                available: true,
                status: 'AVAILABLE'
            };
        });
    },

    registerCustomer: async ({ name, email, phone, password }) => {
        await request('/api/v1/customers', {
            method: 'POST',
            body: JSON.stringify({ displayName: name, email, phoneNumber: phone || null, password })
        });
        return publicApi.loginCustomer({ email, password });
    },

    loginCustomer: async ({ email, password }) => {
        const session = await request('/api/v1/auth/login', {
            method: 'POST',
            body: JSON.stringify({ email, password })
        });
        if (session?.role !== 'CUSTOMER') {
            throw new PublicApiError('Please sign in with a customer account.', 403, session);
        }
        saveCustomerToken(session.accessToken);
        return session;
    },

    holdBookingSlot: async ({ employeeId, treatmentId, bookingDate, startTime, endTime }) => {
        const instant = slotInstants.get(slotKey(employeeId, bookingDate, startTime));
        if (!instant) {
            throw new PublicApiError('This time is no longer available. Please choose another time.', 409, null);
        }
        const hold = await withSlotConflictMessage(request('/api/v1/booking-holds', {
            method: 'POST',
            headers: authHeaders(),
            body: JSON.stringify({
                organizationId: ORGANIZATION_ID,
                staffId: employeeId,
                serviceId: treatmentId,
                startTime: instant
            })
        }));
        holdContexts.set(hold.holdToken, {
            staffId: employeeId,
            serviceId: treatmentId,
            startInstant: instant,
            bookingDate,
            startTime,
            endTime
        });
        return {
            id: hold.holdToken,
            holdAccessToken: hold.holdToken,
            expiresAt: hold.expiresAt
        };
    },

    // Releases a hold that hasn't been turned into a booking yet.
    cancelBooking: (holdId) =>
        request(`/api/v1/booking-holds/${holdId}`, { method: 'DELETE', headers: authHeaders() }),

    releaseHoldOnPageLeave: (holdId) => {
        const headers = authHeaders();
        if (!headers) return;
        fetch(buildRequestUrl(`/api/v1/booking-holds/${holdId}`).toString(), {
            method: 'DELETE',
            headers,
            keepalive: true
        }).catch(() => {});
    },

    // Nothing to validate up front: the booking request itself re-checks the hold and the slot.
    validateHeldBookingCheckout: async (holdId, { customer }) => {
        const context = holdContexts.get(holdId);
        if (!context) {
            throw new PublicApiError('This appointment hold has expired. Please choose another time.', 409, null);
        }
        context.customer = customer;
        return {};
    },

    // Turns the hold into a booking and returns the PaymentIntent the page then confirms with
    // Stripe.js using the customer's confirmation token.
    prepareHeldBookingCheckout: async (holdId, { customer, confirmationTokenId }) => {
        const context = holdContexts.get(holdId);
        if (!context) {
            throw new PublicApiError('This appointment hold has expired. Please choose another time.', 409, null);
        }
        context.customer = customer;
        if (!context.booking) {
            context.booking = await withSlotConflictMessage(request(`/api/v1/organizations/${ORGANIZATION_ID}/bookings`, {
                method: 'POST',
                headers: authHeaders(),
                body: JSON.stringify({
                    staffId: context.staffId,
                    serviceId: context.serviceId,
                    startTime: context.startInstant,
                    holdToken: holdId
                })
            }));
        }
        const clientSecret = context.booking.clientSecret;
        return {
            bookingId: context.booking.id,
            clientSecret,
            paymentIntentId: clientSecret ? clientSecret.split('_secret_')[0] : null,
            paymentStatus: 'requires_confirmation',
            confirmationTokenId
        };
    },

    // Payment is confirmed by Stripe's webhook on the server; here we only hand back the booking.
    confirmHeldBooking: async (holdId) => {
        const context = holdContexts.get(holdId);
        if (!context?.booking) {
            throw new PublicApiError('The booking could not be found. Please try again.', 409, null);
        }
        holdContexts.delete(holdId);
        bookingContexts.set(context.booking.id, context);
        return toBookingResult(context.booking, context);
    },

    getBooking: async (bookingId) => {
        const booking = await request(`/api/v1/my-bookings/${bookingId}`, { headers: authHeaders() });
        return toBookingResult(booking, bookingContexts.get(bookingId));
    }
};
