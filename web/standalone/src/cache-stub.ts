import { useQueryCache } from '@pinia/colada';

// Lazy stub: defer useQueryCache() until first access so it runs
// after Pinia + PiniaColada are installed on the app.
let _cache: ReturnType<typeof useQueryCache> | undefined;
export const cache = new Proxy({} as ReturnType<typeof useQueryCache>, {
  get(_target, prop, receiver) {
    if (!_cache) _cache = useQueryCache();
    return Reflect.get(_cache, prop, receiver);
  },
});

export function withOnSuccess<TArgs extends unknown[], TReturn>(
  apiCall: (...args: TArgs) => Promise<TReturn>,
  onSuccess: (ret: TReturn, ...args: TArgs) => void,
) {
  return (...args: TArgs) =>
    apiCall(...args).then((ret) => {
      onSuccess(ret, ...args);
      return ret;
    });
}
