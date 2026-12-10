/** Expected failure of a management operation: status and message are safe to return to the client. */
export class ServiceError extends Error { constructor(status, message) { super(message); this.status = status; } }
