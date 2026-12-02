// The change token a temporary-password sign-in answers (M10.1). Memory only: never in the URL, storage or a query
// cache, so a reload drops it and the person signs in with the temporary password again.
let pending: string | null = null;

export const holdChangeToken = (token: string | null) => {
  pending = token;
};

export const heldChangeToken = () => pending;
