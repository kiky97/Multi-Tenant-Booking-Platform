import { Elements, PaymentElement, useElements, useStripe } from '@stripe/react-stripe-js';
import { loadStripe } from '@stripe/stripe-js';
import { useMemo, useState } from 'react';
import { useCheckoutConfig } from '../../features/stripe/useCheckoutConfig';

function PayButton() {
  const stripe = useStripe();
  const elements = useElements();
  const [status, setStatus] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);

  const pay = async () => {
    if (!stripe || !elements) return;
    setSubmitting(true);
    setStatus(null);
    try {
      // Payment methods that need a redirect (3-D Secure, bank redirects) require a return_url.
      const result = await stripe.confirmPayment({
        elements,
        confirmParams: { return_url: window.location.href },
        redirect: 'if_required',
      });
      if (result.error) {
        setStatus(result.error.message ?? 'Payment could not be confirmed.');
      } else {
        setStatus(`Payment intent status: ${result.paymentIntent?.status}. The booking becomes CONFIRMED once the Stripe webhook reports success.`);
      }
    } catch {
      setStatus('Payment could not be confirmed.');
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <div>
      <button type="button" onClick={pay} disabled={!stripe || submitting}>{submitting ? 'Processing…' : 'Pay'}</button>
      {status && <p className="console-muted">{status}</p>}
    </div>
  );
}

export default function StripePaymentSection({ clientSecret }: { clientSecret: string }) {
  const { data: config, isLoading, error } = useCheckoutConfig();
  const publishableKey = config?.stripePublishableKey;
  // Elements must keep the same Stripe promise; creating a new one on every render breaks the form.
  const stripePromise = useMemo(() => (publishableKey ? loadStripe(publishableKey) : null), [publishableKey]);

  if (isLoading) return <p className="console-muted">Loading payment form…</p>;
  if (error || !config || !stripePromise) return <p className="console-error">Could not load Stripe configuration.</p>;

  return (
    <Elements stripe={stripePromise} options={{ clientSecret }}>
      <PaymentElement />
      <PayButton />
    </Elements>
  );
}
