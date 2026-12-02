class ApiError(Exception):
    def __init__(self, status: int, code: str, message: str, retryable: bool = False):
        super().__init__(code)
        self.status = status
        self.code = code
        self.message = message
        self.retryable = retryable


def unauthorized() -> ApiError:
    return ApiError(401, "UNAUTHORIZED", "Sign in to continue.")


def unavailable() -> ApiError:
    return ApiError(503, "PROVIDER_UNAVAILABLE", "The service is temporarily unavailable.", True)


def timed_out() -> ApiError:
    return ApiError(504, "TIMEOUT", "The service took too long to reply.", True)
