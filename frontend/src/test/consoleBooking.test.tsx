import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { saveSession } from '../features/auth/session';
import BookPage from '../pages/console/BookPage';

const ORG_ID = '11111111-1111-1111-1111-111111111111';
const STAFF_ID = '22222222-2222-2222-2222-222222222222';
const SERVICE_ID = '33333333-3333-3333-3333-333333333333';

const apiMocks = vi.hoisted(() => ({
  createHold: vi.fn(),
  createBooking: vi.fn(),
  releaseHold: vi.fn(),
  listBookings: vi.fn(async () => []),
}));

vi.mock('../features/booking/api', () => apiMocks);
vi.mock('../features/organizations/api', () => ({
  listOrganizations: vi.fn(async () => [{ id: ORG_ID, name: 'Salon', timezone: 'Asia/Shanghai' }]),
  createOrganization: vi.fn(),
}));
vi.mock('../features/services/api', () => ({
  listServices: vi.fn(async () => [{ id: SERVICE_ID, name: 'Cut', durationMinutes: 30, price: 20 }]),
  createService: vi.fn(),
}));
vi.mock('../features/staff/api', () => ({
  listStaff: vi.fn(async () => [{ id: STAFF_ID, name: 'Alex', email: null }]),
  createStaff: vi.fn(),
}));

const renderPage = () =>
  render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <MemoryRouter>
        <BookPage />
      </MemoryRouter>
    </QueryClientProvider>,
  );

const fillSlot = async () => {
  await screen.findByRole('option', { name: 'Cut (30 min)' });
  await screen.findByRole('option', { name: 'Alex' });
  await screen.findByText(/Start time \(Asia\/Shanghai\)/);
  fireEvent.change(screen.getByLabelText(/Service/), { target: { value: SERVICE_ID } });
  fireEvent.change(screen.getByLabelText(/Staff/), { target: { value: STAFF_ID } });
  fireEvent.change(screen.getByLabelText(/Start time/), { target: { value: '2027-01-15T09:00' } });
};

describe('console booking page', () => {
  beforeEach(() => {
    localStorage.clear();
    vi.clearAllMocks();
    apiMocks.createHold.mockResolvedValue({
      holdToken: 'hold-1',
      expiresAt: '2027-01-15T00:55:00Z',
    });
    apiMocks.createBooking.mockResolvedValue({
      id: 'booking-1',
      status: 'HELD',
      clientSecret: null,
    });
    apiMocks.releaseHold.mockResolvedValue(undefined);
  });

  it('sends the start time in the organization time zone and books for the given customer', async () => {
    saveSession({ accessToken: 'token', role: 'PROVIDER' });
    localStorage.setItem('organizationId', ORG_ID);
    renderPage();
    await fillSlot();

    fireEvent.click(screen.getByRole('button', { name: 'Hold this slot' }));
    await screen.findByText(/Slot held until 08:55 \(Asia\/Shanghai\)/);
    expect(apiMocks.createHold).toHaveBeenCalledWith({
      organizationId: ORG_ID,
      staffId: STAFF_ID,
      serviceId: SERVICE_ID,
      startTime: '2027-01-15T01:00:00.000Z',
    });

    const confirm = screen.getByRole('button', { name: 'Confirm booking' });
    expect(confirm).toBeDisabled();
    fireEvent.change(screen.getByLabelText('Customer ID'), { target: { value: ' customer-9 ' } });
    fireEvent.click(confirm);

    await waitFor(() => expect(apiMocks.createBooking).toHaveBeenCalledWith(ORG_ID, {
      customerId: 'customer-9',
      staffId: STAFF_ID,
      serviceId: SERVICE_ID,
      startTime: '2027-01-15T01:00:00.000Z',
      holdToken: 'hold-1',
    }));
  });

  it('lets a customer book for themselves without a customer ID', async () => {
    saveSession({ accessToken: 'token', role: 'CUSTOMER' });
    localStorage.setItem('organizationId', ORG_ID);
    renderPage();
    await fillSlot();

    fireEvent.click(screen.getByRole('button', { name: 'Hold this slot' }));
    const confirm = await screen.findByRole('button', { name: 'Confirm booking' });
    expect(screen.queryByLabelText('Customer ID')).not.toBeInTheDocument();
    fireEvent.click(confirm);

    await waitFor(() => expect(apiMocks.createBooking).toHaveBeenCalled());
    expect(apiMocks.createBooking.mock.calls[0][1].customerId).toBeUndefined();
  });

  it('releases the hold when choosing another time', async () => {
    saveSession({ accessToken: 'token', role: 'PROVIDER' });
    localStorage.setItem('organizationId', ORG_ID);
    renderPage();
    await fillSlot();

    fireEvent.click(screen.getByRole('button', { name: 'Hold this slot' }));
    fireEvent.click(await screen.findByRole('button', { name: 'Choose another time' }));

    await waitFor(() => expect(apiMocks.releaseHold).toHaveBeenCalledWith('hold-1'));
    expect(screen.getByRole('button', { name: 'Hold this slot' })).toBeInTheDocument();
  });
});

describe('console session', () => {
  it('forgets the previous user\'s organization on a new login', () => {
    localStorage.setItem('organizationId', ORG_ID);
    saveSession({ accessToken: 'token-2', role: 'PROVIDER' });
    expect(localStorage.getItem('organizationId')).toBeNull();
    expect(localStorage.getItem('accessToken')).toBe('token-2');
  });
});
