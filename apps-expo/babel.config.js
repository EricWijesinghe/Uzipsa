// Used by Jest across the workspace; Metro in each app applies babel-preset-expo on its own.
module.exports = (api) => {
  api.cache(true);
  return { presets: ['babel-preset-expo'] };
};
