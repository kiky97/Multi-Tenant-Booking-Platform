import { Link } from 'react-router-dom';
import { useBookings } from '../../features/booking/useBookings';
import { selectedOrganization } from '../../features/organizations/organizationStorage';
import { useOrganizations } from '../../features/organizations/useOrganizations';
import { browserTimeZone, formatInZone, formatTimeInZone } from '../../utils/zonedTime';

export default function BookingsPage() {
  const organizationId = selectedOrganization();
  const { data: bookings = [], isLoading, error } = useBookings(organizationId);
  const { data: organizations = [] } = useOrganizations();
  const timeZone = organizations.find((organization) => organization.id === organizationId)?.timezone ?? browserTimeZone();

  if (!organizationId) {
    return <p>Select an <Link to="/console/organizations">organization</Link> first.</p>;
  }

  return (
    <div>
      <h2>Bookings</h2>
      <p className="console-muted">Times are shown in {timeZone}.</p>
      {isLoading && <p className="console-muted">Loading…</p>}
      {error && <p className="console-error">Could not load bookings.</p>}
      <ul className="console-list">
        {bookings.map((booking) => (
          <li key={booking.id}>
            <span>{formatInZone(booking.startTime, timeZone)} – {formatTimeInZone(booking.endTime, timeZone)}</span>
            <span>{booking.status}</span>
          </li>
        ))}
        {bookings.length === 0 && !isLoading && <li className="console-muted">No bookings yet.</li>}
      </ul>
    </div>
  );
}
