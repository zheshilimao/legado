export const isPromptCanceled = (reason: unknown) =>
  reason === 'cancel' || reason === 'close'

export const ignorePromptCancel = (reason: unknown) => {
  if (!isPromptCanceled(reason)) throw reason
}
