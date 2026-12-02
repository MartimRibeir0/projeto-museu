"""add photo position column for collection ordering

Revision ID: a81f3b72c910
Revises: 55c9058a2430
Create Date: 2026-12-02 22:25:00.000000

"""
from typing import Sequence, Union

from alembic import op
import sqlalchemy as sa


revision: str = 'a81f3b72c910'
down_revision: Union[str, None] = '55c9058a2430'
branch_labels: Union[str, Sequence[str], None] = None
depends_on: Union[str, Sequence[str], None] = None


def upgrade() -> None:
    op.add_column('photos', sa.Column('position', sa.Integer(), nullable=False, server_default='0'))


def downgrade() -> None:
    with op.batch_alter_table('photos') as batch_op:
        batch_op.drop_column('position')
