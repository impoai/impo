import assert from 'node:assert/strict';
import test from 'node:test';
import { textStyle } from '../src/generated-ui-text-style';

test('native text line-height multipliers remain multipliers in Web and Desktop', () => {
  for (const line of [1.5, '1.5']) assert.equal(textStyle({'line-height':line}).lineHeight,1.5);
  assert.equal(textStyle({'line-height':'44px'}).lineHeight,'22px');
  assert.equal(textStyle({'font-size':'34px'}).fontSize,17);
  assert.equal(textStyle({'font-weight':'medium'}).fontWeight,500);
  assert.equal(textStyle({'line-clamp':2}).WebkitLineClamp,2);
  assert.equal(textStyle({'line-clamp':0}).WebkitLineClamp,undefined);
});
