import { useState } from 'react';
import { KeyRound, Mail, Phone, UserRound } from 'lucide-react';

import GoldButton from '../ui/GoldButton';
import { publicApi } from '../../api/publicApi';

/**
 * Sign-in step of the booking flow: a customer account is required to hold a slot and pay, so
 * new guests register here and returning ones log in.
 */
export default function CustomerAuthPanel({ onSignedIn, busy = false }) {
    const [mode, setMode] = useState('register');
    const [form, setForm] = useState({ name: '', email: '', phone: '', password: '' });
    const [submitting, setSubmitting] = useState(false);
    const [error, setError] = useState('');
    const isRegister = mode === 'register';

    function update(field, value) {
        setForm((prev) => ({ ...prev, [field]: value }));
        setError('');
    }

    async function handleSubmit(event) {
        event.preventDefault();
        setSubmitting(true);
        setError('');

        try {
            const credentials = { email: form.email.trim(), password: form.password };
            if (isRegister) {
                await publicApi.registerCustomer({
                    ...credentials,
                    name: form.name.trim(),
                    phone: form.phone.trim()
                });
            } else {
                await publicApi.loginCustomer(credentials);
            }
            await onSignedIn({
                name: form.name.trim(),
                email: credentials.email,
                phone: form.phone.trim()
            });
        } catch (submitError) {
            setError(
                submitError?.status === 401
                    ? 'The email or password is incorrect.'
                    : submitError?.status === 409
                      ? 'An account with this email already exists. Please sign in instead.'
                      : submitError?.message || 'Could not sign you in. Please try again.'
            );
        } finally {
            setSubmitting(false);
        }
    }

    const disabled = submitting || busy;

    return (
        <form className="booking-form-panel" onSubmit={handleSubmit} aria-label="Customer sign in">
            <p>
                {isRegister
                    ? 'Create an account to hold your appointment and pay securely.'
                    : 'Sign in to hold your appointment.'}
            </p>
            <div className="booking-form-grid">
                {isRegister ? (
                    <label className="booking-form-field">
                        <span>
                            <UserRound size={15} />
                            Full name
                        </span>
                        <input
                            className="payment-input"
                            value={form.name}
                            onChange={(event) => update('name', event.target.value)}
                            autoComplete="name"
                            required
                        />
                    </label>
                ) : null}
                <label className="booking-form-field">
                    <span>
                        <Mail size={15} />
                        Email
                    </span>
                    <input
                        className="payment-input"
                        type="email"
                        value={form.email}
                        onChange={(event) => update('email', event.target.value)}
                        autoComplete="email"
                        required
                    />
                </label>
                {isRegister ? (
                    <label className="booking-form-field">
                        <span>
                            <Phone size={15} />
                            Phone (optional)
                        </span>
                        <input
                            className="payment-input"
                            type="tel"
                            value={form.phone}
                            onChange={(event) => update('phone', event.target.value)}
                            autoComplete="tel"
                        />
                    </label>
                ) : null}
                <label className="booking-form-field">
                    <span>
                        <KeyRound size={15} />
                        Password
                    </span>
                    <input
                        className="payment-input"
                        type="password"
                        value={form.password}
                        onChange={(event) => update('password', event.target.value)}
                        autoComplete={isRegister ? 'new-password' : 'current-password'}
                        minLength={isRegister ? 8 : undefined}
                        required
                    />
                </label>
            </div>
            {error ? <div className="booking-status-card booking-status-card-error">{error}</div> : null}
            <GoldButton type="submit" disabled={disabled}>
                {disabled ? 'Please wait…' : isRegister ? 'Create account and hold time' : 'Sign in and hold time'}
            </GoldButton>
            <button
                type="button"
                className="booking-link-button"
                onClick={() => {
                    setMode(isRegister ? 'login' : 'register');
                    setError('');
                }}
                disabled={disabled}
            >
                {isRegister ? 'Already have an account? Sign in' : 'New here? Create an account'}
            </button>
        </form>
    );
}
