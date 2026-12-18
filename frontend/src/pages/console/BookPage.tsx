import axios from 'axios';
import { useState } from 'react';
import { Link } from 'react-router-dom';
import { getSession } from '../../features/auth/session';
import { createBooking, createHold, releaseHold } from '../../features/booking/api';
import { useInvalidateBookings } from '../../features/booking/useBookings';
import { selectedOrganization } from '../../features/organizations/organizationStorage';
import { useOrganizations } from '../../features/organizations/useOrganizations';
import { useServices } from '../../features/services/useServices';
import { useStaff } from '../../features/staff/useStaff';
import type { Booking, Hold } from '../../types/booking';
import { browserTimeZone, formatTimeInZone, zonedLocalToIso } from '../../utils/zonedTime';
import StripePaymentSection from './StripePaymentSection';

const describeError = (err: unknown, fallback: string): string => {
  if (axios.isAxiosError(err)) {
    const body = err.response?.data as { message?: string } | undefined;
    return `${fallback} (HTTP ${err.response?.status ?? '?'}${body?.message ? `: ${body.message}` : ''})`;
  }
  return fallback;
};

export default function BookPage() {
  const organizationId = selectedOrganization();
  const { data: services = [] } = useServices(organizationId);
  const { data: staff = [] } = useStaff(organizationId);
  const { data: organizations = [] } = useOrganizations();
  const invalidateBookings = useInvalidateBookings(organizationId);
  const isCustomer = getSession()?.role === 'CUSTOMER';
  // The backend checks the slot against the organization's opening hours in its own time zone,
  // so the entered wall-clock time must be read in that zone, not the browser's.
  const timeZone = organizations.find((organization) => organization.id === organizationId)?.timezone ?? browserTimeZone();

  const [serviceId, setServiceId] = useState('');
  const [staffId, setStaffId] = useState('');
  const [startLocal, setStartLocal] = useState('');
  const [customerId, setCustomerId] = useState('');

  const [hold, setHold] = useState<Hold | null>(null);
  const [holding, setHolding] = useState(false);
  const [holdError, setHoldError] = useState<string | null>(null);

  const [booking, setBooking] = useState<Booking | null>(null);
  const [confirming, setConfirming] = useState(false);
  const [bookingError, setBookingError] = useState<string | null>(null);

  if (!organizationId) {
    return <p>Select an <Link to="/console/organizations">organization</Link> first.</p>;
  }

  const canHold = Boolean(serviceId && staffId && startLocal);
  const startTime = zonedLocalToIso(startLocal, timeZone);

  const requestHold = async () => {
    setHoldError(null);
    setHolding(true);
    try {
      const result = await createHold({ organizationId, staffId, serviceId, startTime });
      setHold(result);
    } catch (err) {
      setHoldError(describeError(err, 'Could not hold this slot — it may already be taken.'));
    } finally {
      setHolding(false);
    }
  };

  const confirmBooking = async () => {
    if (!hold) return;
    setBookingError(null);
    setConfirming(true);
    try {
      const result = await createBooking(organizationId, {
        // Customers book for themselves; staff must say which customer the booking is for.
        customerId: customerId.trim() || undefined,
        staffId,
        serviceId,
        startTime,
        holdToken: hold.holdToken,
      });
      setBooking(result);
      void invalidateBookings();
    } catch (err) {
      setBookingError(describeError(err, 'Could not confirm the booking.'));
    } finally {
      setConfirming(false);
    }
  };

  const chooseAnotherTime = async () => {
    if (!hold) return;
    const token = hold.holdToken;
    setHold(null);
    setBookingError(null);
    try {
      await releaseHold(token);
    } catch {
      // The hold expires on its own; nothing else to do.
    }
  };

  const canConfirm = isCustomer || Boolean(customerId.trim());

  return (
    <div>
      <h2>Book a slot</h2>

      <section className="console-step">
        <h3>1. Choose service, staff, and time</h3>
        <div className="console-form">
          <label>
            Service
            <select value={serviceId} onChange={(event) => setServiceId(event.target.value)} disabled={Boolean(hold)}>
              <option value="">Select a service</option>
              {services.map((service) => (
                <option key={service.id} value={service.id}>{service.name} ({service.durationMinutes} min)</option>
              ))}
            </select>
          </label>
          <label>
            Staff
            <select value={staffId} onChange={(event) => setStaffId(event.target.value)} disabled={Boolean(hold)}>
              <option value="">Select a staff member</option>
              {staff.map((member) => <option key={member.id} value={member.id}>{member.name}</option>)}
            </select>
          </label>
          <label>
            Start time ({timeZone})
            <input type="datetime-local" value={startLocal} onChange={(event) => setStartLocal(event.target.value)} disabled={Boolean(hold)} />
          </label>
          {!hold && (
            <button type="button" onClick={requestHold} disabled={!canHold || holding}>
              {holding ? 'Holding…' : 'Hold this slot'}
            </button>
          )}
          {holdError && <p className="console-error">{holdError}</p>}
        </div>
      </section>

      {hold && (
        <section className="console-step">
          <h3>2. Confirm the booking</h3>
          <p className="console-muted">
            Slot held until {formatTimeInZone(hold.expiresAt, timeZone)} ({timeZone}). This lock is what stops another
            customer from double-booking the same time — see the hold token below.
          </p>
          <p className="console-muted">Hold token: {hold.holdToken}</p>
          {!booking && (
            <div className="console-form">
              {!isCustomer && (
                <label>
                  Customer ID
                  <input
                    type="text"
                    placeholder="Paste the Customer ID from registration"
                    value={customerId}
                    onChange={(event) => setCustomerId(event.target.value)}
                  />
                </label>
              )}
              <button type="button" onClick={confirmBooking} disabled={!canConfirm || confirming}>
                {confirming ? 'Confirming…' : 'Confirm booking'}
              </button>
              <button type="button" onClick={chooseAnotherTime} disabled={confirming}>
                Choose another time
              </button>
              {bookingError && <p className="console-error">{bookingError}</p>}
            </div>
          )}
        </section>
      )}

      {booking && (
        <section className="console-step">
          <h3>3. Pay</h3>
          <p className="console-muted">Booking {booking.id} is {booking.status}. It becomes CONFIRMED only once Stripe's webhook reports a successful payment.</p>
          {booking.clientSecret ? (
            <StripePaymentSection clientSecret={booking.clientSecret} />
          ) : (
            <p className="console-muted">No payment is required for this booking.</p>
          )}
        </section>
      )}
    </div>
  );
}
